package com.superboyyy.mosinputglass.doubao;

import android.app.Dialog;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.WeakHashMap;

import android.content.SharedPreferences;

import io.github.libxposed.api.XposedModule;

/** HyperOS 豆包输入法专用：系统液态玻璃、iOS 按键样式和对应的显示适配。 */
public class Main extends XposedModule {
    static final String TAG = "WGlass";
    static Main self;
    /** 豆包输入法自己的视图类名前缀。 */
    static final String ownerPrefix = "com.bytedance.";

    private final WeakHashMap<View, Boolean> layoutHooked = new WeakHashMap<>();
    private final List<WeakReference<View>> insetViews = new ArrayList<>();
    private final WeakHashMap<View, android.view.ViewTreeObserver.OnGlobalLayoutListener> cornerListeners = new WeakHashMap<>();
    private SharedPreferences prefs;
    /** 远程配置的监听器；SharedPreferences 只弱引用监听器，所以要自己拿着。 */
    private SharedPreferences.OnSharedPreferenceChangeListener prefsListener;
    private WeakReference<InputMethodService> imsRef;
    private WeakReference<View> rootRef;
    private final Runnable prefsApply = () -> {
        View root = rootRef == null ? null : rootRef.get();
        InputMethodService ims = imsRef == null ? null : imsRef.get();
        if (root != null && ims != null && root.isShown()) safeApply(ims, root);
    };
    private WeakReference<View> glassRef;
    private boolean active;              // 当前效果是否已经套上

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        self = this;
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam lp) {
        if (!lp.isFirstPackage()) return;
        if (!Config.PKG_DOUBAO.equals(lp.getPackageName())) return;
        self = this;
        try {
            prefs = getRemotePreferences(Config.PREFS);
            // 设置界面一次会改很多个键（打开时整份同步）：合并成一次，并且只在键盘显示着的时候应用
            // （键盘隐藏后窗口的 Surface 已经释放，下次显示时 onWindowShown 会重新应用）
            prefsListener = (sp, key) -> {
                View root = rootRef == null ? null : rootRef.get();
                InputMethodService ims = imsRef == null ? null : imsRef.get();
                if (Config.RESTART_IME.equals(key)) {
                    // 只结束跑着输入法服务的那个进程；系统会把默认输入法重新拉起来（不是强行停止，默认输入法不会被换掉）
                    if (ims == null) return;
                    log("restart requested, killing " + android.os.Process.myPid());
                    new android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 150);
                    return;
                }
                if (root == null || ims == null) return;
                root.removeCallbacks(prefsApply);
                root.postDelayed(prefsApply, 50);
            };
            prefs.registerOnSharedPreferenceChangeListener(prefsListener);
            log("loaded in " + lp.getPackageName() + " (" + getFrameworkName() + " " + getFrameworkVersion()
                    + ", API " + getApiVersion() + "), settings=" + prefs.getAll().size() + " keys");
        } catch (Throwable t) {
            log("loaded in " + lp.getPackageName() + ", remote preferences unavailable: " + t);
        }

        Hook apply = new Hook() {
            @Override protected void after(Hook.P p) {
                InputMethodService ims = (InputMethodService) p.thisObject;
                View root = imeRoot(ims);
                if (root != null) root.post(() -> safeApply(ims, root));
            }
        };
        hookAll(InputMethodService.class, "setInputView", apply);
        hookAll(InputMethodService.class, "onStartInputView", apply);
        hookAll(InputMethodService.class, "onWindowShown", new Hook() {
            @Override protected void after(Hook.P p) {
                InputMethodService ims = (InputMethodService) p.thisObject;
                View root = imeRoot(ims);
                if (root == null) return;
                imsRef = new WeakReference<>(ims);
                rootRef = new WeakReference<>(root);
                root.post(() -> safeApply(ims, root));
            }
        });
        hookPanelSkip();
        hookLogo();
    }

    /** 按名字 hook 一个类里声明的所有同名方法（等同于旧 API 的 XposedBridge.hookAllMethods）。 */
    static int hookAll(Class<?> c, String name, Hook h) {
        int n = 0;
        for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name) || java.lang.reflect.Modifier.isAbstract(m.getModifiers())) continue;
            try {
                self.hook(m).intercept(h.hooker());
                n++;
            } catch (Throwable t) {
                log("hook " + c.getSimpleName() + "." + name + " failed: " + t);
            }
        }
        return n;
    }

    // HyperOS 玻璃模式下去掉豆包自带底板，并把灰色按键改成 iOS 配色。
    static volatile boolean skipEnabled = false;
    static volatile float keyAlpha = 1f;
    private static View owner;       // 当前正在 draw 的豆包输入法视图（只在 UI 线程访问）
    private static int ownerW, ownerH;

    private void hookPanelSkip() {
        hookAll(View.class, "draw", new Hook() {
            @Override protected void before(Hook.P p) {
                if (!skipEnabled || p.args.length != 1) return;
                View v = (View) p.thisObject;
                p.setObjectExtra("prevCur", cur);
                cur = v;                                   // 任意类：用来算底色在当前画布里的位置
                if (v.getClass().getName().startsWith(ownerPrefix)) {
                    p.setObjectExtra("prev", owner);
                    p.setObjectExtra("owned", Boolean.TRUE);
                    owner = v; ownerW = v.getWidth(); ownerH = v.getHeight();
                }
            }
            @Override protected void after(Hook.P p) {
                if (p.args.length != 1) return;
                if (cur == p.thisObject) cur = (View) p.getObjectExtra("prevCur");
                if (p.getObjectExtra("owned") == null || owner != p.thisObject) return;
                View prev = (View) p.getObjectExtra("prev");
                owner = prev;
                if (prev != null) { ownerW = prev.getWidth(); ownerH = prev.getHeight(); }
            }
        });

        // 豆包候选字左右的内边距（约 9dp）比较大，候选之间空得太开：测量前按 0.55 比例缩小。
            // 单字候选的宽度由最小宽度（约 36dp，候选本身和外面包的那层都设了）撑着，内边距缩了也不变窄，所以最小宽度也按同一比例缩。
            // 候选之间的外间距按 1.6 倍放大；第一个候选的位置不动。记住原值，豆包重设时重新按原值算。
            hookAll(android.widget.TextView.class, "onMeasure", new Hook() {
                @Override protected void before(Hook.P p) {
                    Class<?> cc = candClass;
                    if (cc == null || p.thisObject.getClass() != cc) return;
                    android.widget.TextView v = (android.widget.TextView) p.thisObject;
                    float f = skipEnabled && keyIos ? candPadF : 1f;
                    // e: 原左、原右、设的左、设的右、原最小宽、设的最小宽
                    int[] e = candPads.get(v);
                    if (e == null) { e = new int[6]; e[2] = e[3] = e[5] = -1; candPads.put(v, e); }
                    int l = v.getPaddingLeft(), r = v.getPaddingRight(), mw = v.getMinWidth();
                    if (l != e[2] || r != e[3]) { e[0] = l; e[1] = r; }
                    if (mw != e[5]) e[4] = mw;
                    int nl = Math.round(e[0] * f), nr = Math.round(e[1] * f);
                    int nmw = e[4] > 0 && e[4] < 100000 ? Math.round(e[4] * f) : e[4];
                    e[2] = nl; e[3] = nr; e[5] = nmw;
                    if (nl != l || nr != r) v.setPadding(nl, v.getPaddingTop(), nr, v.getPaddingBottom());
                    if (nmw != mw) v.setMinWidth(nmw);
                    // 外面那层 FrameLayout 的最小宽度（测完子 View 后才用，所以这里改了本次测量就生效）
                    if (v.getParent() instanceof View) {
                        View pv = (View) v.getParent();
                        // pe: 原最小宽、设的最小宽、原左外边距、设的左外边距
                        int[] pe = candPads.get(pv);
                        if (pe == null) { pe = new int[]{0, -1, 0, -1}; candPads.put(pv, pe); }
                        int pm = pv.getMinimumWidth();
                        if (pm != pe[1]) pe[0] = pm;
                        int npm = Math.round(pe[0] * f);
                        pe[1] = npm;
                        if (npm != pm) pv.setMinimumWidth(npm);
                        // 候选之间的外间距按 1.6 倍放大；第一个候选不动，保持和拼音行左对齐。
                        // 在测量途中直接改字段，不触发重新布局；RecyclerView 摆放子 View 时才读外边距
                        if (pv.getLayoutParams() instanceof ViewGroup.MarginLayoutParams && pv.getParent() instanceof View) {
                            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) pv.getLayoutParams();
                            if (lp.leftMargin != pe[3]) pe[2] = lp.leftMargin;
                            float g = skipEnabled && keyIos && adapterPos((View) pv.getParent(), pv) > 0 ? candGapF : 1f;
                            int nm = Math.round(pe[2] * g);
                            pe[3] = nm;
                            lp.leftMargin = nm;
                        }
                    }
                }
        });

        // 豆包按键上的字比微信细：iOS 配色时把键盘（KeyboardView）里画的字临时换成中粗（500），画完换回去
            // 豆包的按键文字（KeyboardView）和候选字（CandidateItemView）比微信大一点、候选字是 85% 黑，看起来发虚：
            // iOS 配色时按微信的大小和粗细临时改画笔（字号缩放、候选字改成实黑、可选的细描边加粗），画完换回去
        Hook text = new Hook() {
                @Override protected void before(Hook.P p) {
                    if (!skipEnabled || !keyIos || selfDraw || owner == null) return;
                    String on = owner.getClass().getSimpleName();
                    boolean key = on.equals("KeyboardView"), cand = on.equals("CandidateItemView");
                    // 左上角的拼音行：候选栏里 HorizontalScrollView 里的 TextView
                    boolean pinyin = !key && !cand && on.equals("CandidateToolbarHostLayout") && cur instanceof android.widget.TextView
                            && cur.getParent() instanceof android.widget.HorizontalScrollView;
                    if (!key && !cand && !pinyin) return;
                    Paint pt = lastPaint(p.args);
                    if (pt == null || pt.getStyle() != Paint.Style.FILL || isIconText(p.args[0])) return;
                    android.graphics.Typeface tf = pt.getTypeface();
                    boolean medium = tf != null && tf.getWeight() >= 500;      // 豆包高亮的第一个候选：保持它自己的中粗
                    boolean latin = hasAscii(p.args[0]);
                    // 换成微信的 WE 字体（只有拉丁字母/数字/符号，中文自动回落到系统字体）：字形一样了，粗细也就一样，不用再描边
                    android.graphics.Typeface we = latin && !medium && dbWeFont ? weTypeface() : null;
                    float scale, bold, spacing = -1f;
                    if (pinyin) {
                        scale = 1f; bold = 0f;
                    } else if (we != null && cand) {
                        scale = candScaleWe; bold = candBoldWe;
                    } else if (we != null) {
                        // 和微信量出来的：9 键字母一样大但字间距宽一点；26 键字母小 8%；「123」小 12%；「@#」小 10%
                        CharSequence t = text(p.args[0]);
                        boolean letters = hasLetter(t);
                        scale = isDigits(t) ? digitScaleWe : letters ? (layout26 ? lblScale26We : lblScale9We) : symScaleWe;
                        if (!layout26 && letters && t.length() > 1) spacing = lblSpacing9We;
                        bold = 0f;
                    } else if (key) {
                        scale = !layout26 ? lblScale9 : isLetter(p.args[0]) ? lblScale26 : 1f;
                        bold = latin || !dbWeFont ? lblBold : 0f;      // 中文本来就不细，用 WE 字体时中文不再加粗
                    } else {
                        scale = candScale;
                        bold = latin || !dbWeFont ? candBold : 0f;
                    }
                    if (medium) bold = 0f;
                    int c = pt.getColor();
                    boolean black = cand && candBlack && Color.alpha(c) >= 0x80 && Color.alpha(c) < 255
                            && Math.max(Color.red(c), Math.max(Color.green(c), Color.blue(c))) < 0x30;
                    if (we == null && scale == 1f && bold <= 0f && !black) return;
                    float size = pt.getTextSize();
                    p.setObjectExtra("txt", new float[]{Float.intBitsToFloat(c), size, pt.getStrokeWidth()});
                    if (we != null) p.setObjectExtra("tf", tf == null ? (Object) Boolean.FALSE : tf);
                    if (spacing >= 0f) {
                        p.setObjectExtra("ls", pt.getLetterSpacing());
                        pt.setLetterSpacing(spacing);
                    }
                    if (black) pt.setColor(c | 0xFF000000);
                    int xi = p.method.getName().equals("drawText") ? (p.args.length == 4 ? 1 : p.args.length == 6 ? 3 : -1) : -1;
                    boolean canMove = xi > 0 && p.args[xi] instanceof Float && p.args[xi + 1] instanceof Float;
                    float w0 = canMove ? measure(pt, p.args) : 0f;
                    if (we != null) pt.setTypeface(we);
                    float ns = size * scale;
                    if (scale != 1f) pt.setTextSize(ns);
                    if (canMove && (we != null || scale != 1f)) {
                        // 文字宽度变了：按对齐方式补偿 x，让字还在原来的中间；字号变了再按大写字母高（≈ 0.7 字号）补偿 y
                        float w1 = measure(pt, p.args);
                        float dx = pt.getTextAlign() == Paint.Align.LEFT ? (w0 - w1) / 2f
                                : pt.getTextAlign() == Paint.Align.RIGHT ? -(w0 - w1) / 2f : 0f;
                        if (pinyin) dx = 0f;                                   // 拼音行是左对齐的一行字，不居中
                        p.args[xi] = (Float) p.args[xi] + dx;
                        p.args[xi + 1] = (Float) p.args[xi + 1] - (size - ns) * 0.35f;
                    }
                    if (bold > 0f) {
                        pt.setStyle(Paint.Style.FILL_AND_STROKE);
                        pt.setStrokeWidth(pt.getTextSize() * bold);
                    }
                }
                @Override protected void after(Hook.P p) {
                    Object o = p.getObjectExtra("txt");
                    if (o == null) return;
                    Paint pt = lastPaint(p.args);
                    if (pt == null) return;
                    float[] v = (float[]) o;
                    pt.setColor(Float.floatToRawIntBits(v[0]));
                    pt.setTextSize(v[1]);
                    pt.setStyle(Paint.Style.FILL);
                    pt.setStrokeWidth(v[2]);
                    Object tf = p.getObjectExtra("tf");
                    if (tf != null) pt.setTypeface(tf instanceof android.graphics.Typeface ? (android.graphics.Typeface) tf : null);
                    Object ls = p.getObjectExtra("ls");
                    if (ls instanceof Float) pt.setLetterSpacing((Float) ls);
                }
        };
        int textHooks = 0;
        for (String cls : new String[]{"android.graphics.Canvas", "android.graphics.BaseRecordingCanvas"}) {
            try {
                Class<?> c = Class.forName(cls);
                textHooks += hookAll(c, "drawText", text) + hookAll(c, "drawTextRun", text);
            } catch (Throwable t) {
                log("hook text " + cls + " failed: " + t);
            }
        }
        log("hooked " + textHooks + " text ops");

        // 纯色 Drawable 可能绕过画布层的拦截，在 ColorDrawable.draw 再拦一次豆包的面板背景。
        hookAll(ColorDrawable.class, "draw", new Hook() {
            @Override protected void before(Hook.P p) {
                if (!skipEnabled || p.args.length != 1 || !(p.args[0] instanceof android.graphics.Canvas)) return;
                View bv = bgView;
                if (bv == null || bv.getBackground() != p.thisObject || glassW <= 0 || bv.getWidth() < glassW * 0.97f) return;
                if (!(PANEL_BG_IDS.contains(idName(bv)) || hyperGlassOn && insideOverlay(bv))) return;
                android.graphics.Canvas cv = (android.graphics.Canvas) p.args[0];
                if (!hyperGlassOn) glassPatch(cv, new RectF(((Drawable) p.thisObject).getBounds()));
                p.setResult(null);
            }
        });

        hookAll(View.class, "drawBackground", new Hook() {
            @Override protected void before(Hook.P p) {
                if (!skipEnabled) return;
                p.setObjectExtra("prevBg", bgView);
                bgView = (View) p.thisObject;
            }
            @Override protected void after(Hook.P p) {
                if (bgView == p.thisObject) bgView = (View) p.getObjectExtra("prevBg");
            }
        });

        Hook skip = new Hook() {
            @Override protected void before(Hook.P p) {
                if (selfDraw || owner == null || ownerW <= 0 || ownerH <= 0) return;
                String op = p.method.getName();
                // 豆包按住说话：面板下半截「松手结束」那块是一层半透明黑的大椭圆（AsrEllipseView），
                // 它只铺到按键区底边，在键盘底栏上沿戛然而止。记下这个椭圆，在键盘（玻璃视图）的叠加层里把底栏那一段补画上（ArcExt）
                if (keyIos && op.equals("drawOval") && cur != null
                        && cur.getClass().getName().endsWith(".AsrEllipseView")) {
                    Paint pp = lastPaint(p.args);
                    RectF oval = ovalRect(p.args);
                    if (pp != null && oval != null && pp.getStyle() != Paint.Style.STROKE && pp.getShader() == null) {
                        ArcExt.update(cur, oval, pp.getColor());
                    }
                }
                float[] wh = opSize(op, p.args);
                if (wh == null) return;
                boolean fillOp = op.equals("drawRoundRect") || op.equals("drawRect") || op.equals("drawPath")
                        || op.equals("drawPatch") || op.equals("drawDoubleRoundRect");
                boolean keyMode = keyAlpha < 1f || keyIos || keyRadiusPx > 0;
                // 豆包每个按键、每一栏都是单独的 View，按整个键盘的宽度判断底板。
                float fullW = glassW <= 0 ? ownerW * 0.9f : glassW * 0.9f;
                // 豆包每个键下面有一条和键同宽、25px 高的 30% 黑色路径（#4C000000），键面盖住上面大半，
                // 露出来的 4px 就是键底下那条深灰「立体底边」。iOS 配色没有这条边：直接不画
                if (keyIos && op.equals("drawPath") && wh[0] >= 40 && wh[1] < 40 && wh[0] > wh[1] * 3
                        && owner.getClass().getSimpleName().equals("KeyboardView")) {
                    Paint paint = lastPaint(p.args);
                    int c = paint == null ? 0 : paint.getColor();
                    if (paint != null && paint.getStyle() != Paint.Style.STROKE && paint.getShader() == null
                            && Color.alpha(c) < 255 && Math.max(Color.red(c), Math.max(Color.green(c), Color.blue(c))) < 0x20) {
                        p.setResult(null);
                        return;
                    }
                }
                View bv = bgView;
                // 豆包表情页底部的分类栏（emoji_tab、颜文字页的 kaomoji_tab）：栏底（深 #2F2F2F）和每个分类按钮的底（同色）连成一整条，
                // 按钮底还会被当成按键改成按键色，在键盘上很突兀；选中那一格是贴边的直角方块。
                // 第一次画到它时把这些背景直接换掉（styleEmojiTabs）；按钮切换选中时只重画自己，画的时候拦不到，所以不靠拦截
                if (bv != null && bv == cur && wh[0] >= bv.getWidth() * 0.9f && wh[1] >= bv.getHeight() * 0.9f
                        && isEmojiTabBar(bv)) {
                    final View bar = bv;
                    bar.post(() -> styleEmojiTabs(bar));   // 画的过程中不改背景，等这一帧画完
                    if (!hyperGlassOn) glassPatch((android.graphics.Canvas) p.thisObject, opRect(op, p.args));
                    p.setResult(null);
                    return;
                }
                // 豆包打开面板（左上角功能菜单、翻译等）时，顶上那条工具栏（native_candidate_bar）和面板的标题栏、内容区
                // 各自有一块铺满整宽的不透明底色（深 #222222、浅 #E0E2E6），和键盘底色对不上。面板里窄的卡片、按钮的底色不动。
                // HyperOS 玻璃模式：不画，工具栏露出下面的玻璃，面板里的露出面板底下我们铺的玻璃色渐变（OverlayBg）；
                if (bv != null && bv == cur && glassW > 0 && bv.getWidth() >= glassW * 0.97f
                        && wh[0] >= bv.getWidth() * 0.9f && wh[1] >= bv.getHeight() * 0.9f
                        && (PANEL_BG_IDS.contains(idName(bv)) || hyperGlassOn && insideOverlay(bv))) {
                    Paint paint = lastPaint(p.args);
                    if (paint == null || paint.getShader() == null && paint.getBlendMode() == null) {
                        if (!hyperGlassOn) glassPatch((android.graphics.Canvas) p.thisObject, opRect(op, p.args));
                        p.setResult(null);
                        return;
                    }
                }
                if (keyMode && fillOp && wh[0] < fullW && wh[0] >= 40 && wh[1] >= 40) {
                    Paint paint = lastPaint(p.args);
                    if (paint == null || paint.getShader() != null) return;
                    int c = paint.getColor();
                    boolean isFill = paint.getStyle() != Paint.Style.STROKE;
                    boolean translucent = keyIos || keyAlpha < 1f;
                    // 豆包 26 键气泡（T 形路径，比一个键高一倍多）先画一层同形状的淡阴影（#26000000）再画气泡：
                    // 这层要留着，不然气泡和后面同色的按键连成一片、看不出边
                    boolean bubbleShadow = op.equals("drawPath") && wh[1] > ownerH * 0.25f;
                    if (translucent && isFill && Color.alpha(c) < 255 && !bubbleShadow
                            && Math.max(Color.red(c), Math.max(Color.green(c), Color.blue(c))) < 0x20) {
                        p.setResult(null);   // 按键底部的半透明黑色阴影：按键变半透明后会露出来，直接不画
                        return;
                    }
                    // iOS 按键没有描边：只去和刚画的键面一样大的描边（按键外圈）；9 键左边符号列的分隔线
                    // 和描边同色，但比键面宽（伸出列外），要留着
                    // 豆包翻译栏（translate_view）：输入框外圈的描边比输入框本身小一圈，也去掉
                    boolean translateBar = "translate_view".equals(idName(owner));
                    if (keyIos && !isFill && Color.alpha(c) < 0x40 && (translateBar || sameRect(opRect(op, p.args), lastFace))
                            && (Math.min(Color.red(c), Math.min(Color.green(c), Color.blue(c))) > 0xE0
                            || translateBar && Math.max(Color.red(c), Math.max(Color.green(c), Color.blue(c))) < 0x20)) {
                        p.setResult(null);
                        return;
                    }
                    // 按键圆角：只改原本圆角较小的按键（候选栏的圆形按钮不动），键面和描边一起改
                    if (keyRadiusPx > 0 && op.equals("drawRoundRect")) setKeyRadius(p.args, wh);
                    // 豆包的键面是半透明白（字母键 #47FFFFFF、功能键 #14FFFFFF）
                    boolean keyFace = Color.alpha(c) > 0;
                    if (isFill && keyFace && isGray(c)) {
                        keyOwners.put(owner, Boolean.TRUE);
                        lastFace = opRect(op, p.args);
                        // 豆包 9 键 / 26 键用同一个 KeyboardView：窄键（< 10% 宽）只有 26 键有，高键（左边那一列、换行/确定）只有 9 键有
                        if (owner.getClass().getSimpleName().equals("KeyboardView")) {
                            if (wh[0] < ownerW * 0.1f) layout26 = true;
                            else if (wh[1] > ownerH * 0.3f) layout26 = false;
                        }
                        // 灰/白色按键面 -> iOS 配色 / 半透明；彩色强调键、描边、文字不动
                        int target = keyIos ? iosKeyColor() : c;
                        int a = Math.round(Color.alpha(target) * keyAlpha);
                        if (target != c || a != 255) {
                            p.setObjectExtra("color", c);
                            paint.setColor((target & 0x00FFFFFF) | (a << 24));
                        }
                        // 豆包的按键先画进一张位图；按下/松开时只重画那一小块，而且不先擦掉旧的。
                        // 原版键面不透明所以没事，换成半透明白以后会一层层叠上去，松开后那几个键变成纯白：先把这个键的区域擦透明
                        android.graphics.Canvas cv = (android.graphics.Canvas) p.thisObject;
                        // 翻译栏也画在位图里，但输入框左边的「中A」图标底是叠在输入框上面画的，擦了会把输入框挖出一个方块，不擦
                        if (a < 255 && !cv.isHardwareAccelerated() && !translateBar) {
                            // 26 键按下时弹出的气泡是一个 T 形路径（上面宽的头 + 下面连着按键的一截），外框比形状大得多：
                            // 按外框擦会把上一排、左右两边的键一起擦掉。路径只擦它自己的形状
                            if (op.equals("drawPath") && p.args.length > 0 && p.args[0] instanceof android.graphics.Path) {
                                clearPath(cv, (android.graphics.Path) p.args[0]);
                            } else {
                                RectF r = opRect(op, p.args);
                                if (r != null) clearRect(cv, r);
                            }
                        }
                    }
                    return;
                }
                if (wh[0] >= fullW && wh[1] >= ownerH * 0.6f) {
                    // 豆包：按键先画到位图里再整张贴上来（drawBitmap），不能当底板；带混合模式的是圆角遮罩，也不动。
                    // 其余整块纯色（皮肤层、候选栏、InputView 的底）直接不画；不擦成透明，
                    // 因为不确定它们是在子视图之前还是之后画的，擦了可能把按键一起擦掉
                    // 例外：键盘背景图（input_view_image_bg，皮肤图）也是整张位图。豆包按住说话时会给它换上一张发蓝的光晕图，
                    // 在玻璃上露出来，和皮肤图一样不画
                    if (op.equals("drawBitmap") && !(cur != null && "input_view_image_bg".equals(idName(cur)))) return;
                    Paint pp = lastPaint(p.args);
                    if (pp != null && pp.getBlendMode() != null) return;
                    // 我们自己设在玻璃区域（豆包的 InputView）上的底色也会走到这里，不能跳过
                    if (pp != null && (pp.getColor() & 0xFFFFFF) == (tintColor & 0xFFFFFF)) return;
                    // 正在画自己背景的视图（子视图还没画）或者没有子视图的视图：可以擦成透明再补底色，
                    // 这样表情面板这类盖在键盘上的面板能把下面的工具栏/按键盖住
                    View c = cur;
                    boolean safeClear = c != null && (c == bgView
                            || !(c instanceof ViewGroup) || ((ViewGroup) c).getChildCount() == 0);
                    // 豆包的皮肤图（ShapeableImageView）是在自己的离屏层里画的（后面有 DST_OUT 的形状遮罩），
                    // 在里面擦透明擦不到下面 InputView 的底色，再补一层就叠成两层（按键区域比候选栏暗一档）
                    if (c != null && c.getClass().getSimpleName().equals("ShapeableImageView")) safeClear = false;
                    android.graphics.Canvas cv = (android.graphics.Canvas) p.thisObject;
                    if (safeClear && !cv.isHardwareAccelerated()) {
                        // 软件画布 = 豆包的按键位图（贴在 InputView 的底色之上）：只擦透明，不能再补底色。
                        // 输入拼音时「确定」键重画前会先画一笔裁剪到这个键范围的整块黑色，补了底色就叠成一块灰
                        clearRect(cv, opRect(op, p.args));
                    } else if (safeClear) {
                        if (hyperGlassOn && cv.isHardwareAccelerated()) overlayGlass(c);
                        glassPatch(cv, opRect(op, p.args));
                    }
                    p.setResult(null);
                    return;
                }
                // 只有接近整个键盘宽的视图才算底板：面板里的卡片、按钮自己的背景也「占满自己」，但不能去掉
                //（微信首次使用的协议卡片 1112 宽、同意/不同意按钮 333 宽）
                boolean fullWidthOwner = glassW <= 0 || ownerW >= glassW * 0.97f;
                if (fullWidthOwner && wh[0] >= fullW && wh[1] >= ownerH * 0.6f) {
                    // 整块底板：不是简单跳过，而是把这块区域擦成透明（露出窗口背后的系统玻璃）再补画底色。
                    // 这样盖在键盘上面的面板（表情、菜单）也会把下面的键盘一起盖住，不会叠在一起。
                    android.graphics.Canvas cv2 = (android.graphics.Canvas) p.thisObject;
                    if (hyperGlassOn && cv2.isHardwareAccelerated() && cur != null) overlayGlass(cur);
                    glassPatch(cv2, opRect(op, p.args));
                    p.setResult(null);
                }
            }
            @Override protected void after(Hook.P p) {
                Object old = p.getObjectExtra("color");
                if (old instanceof Integer) {
                    Paint paint = lastPaint(p.args);
                    if (paint != null) paint.setColor((Integer) old);
                }
            }
        };
        String[] ops = {"drawColor", "drawPaint", "drawARGB", "drawRGB", "drawRect", "drawRoundRect",
                "drawBitmap", "drawPath", "drawPatch", "drawDoubleRoundRect",
                "drawLine", "drawLines", "drawOval", "drawCircle", "drawArc"};
        for (String cls : new String[]{"android.graphics.BaseRecordingCanvas", "android.graphics.Canvas"}) {
            try {
                Class<?> c = Class.forName(cls);
                int drawHooks = 0;
                for (String op : ops) drawHooks += hookAll(c, op, skip);
                log("hooked " + drawHooks + " draw ops on " + cls);
            } catch (Throwable t) {
                log("hook " + cls + " failed: " + t);
            }
        }
    }

    private static View cur;                 // 当前正在 draw 的视图（任意类）
    private static View bgView;              // 当前正在 drawBackground 的视图
    static boolean selfDraw;                 // 我们自己发出的绘制指令，不要再被拦截
    static volatile int tintColor = 0;       // 玻璃之上那层底色（含不透明度）
    static volatile int glassW = 0;          // 玻璃区域（整个键盘）宽度
    static volatile float tintRadius = 0f;
    static WeakReference<View> glassStatic;
    static WeakReference<View> edgeHostRef;   // 画玻璃边缘的视图（豆包通常是外面一层）
    private static final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** 只把 r 区域擦成透明（r == null 表示整个画布）。 */
    private static void clearRect(android.graphics.Canvas c, RectF r) {
        selfDraw = true;
        try {
            c.save();
            if (r != null) c.clipRect(r);
            c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);
            c.restore();
        } catch (Throwable t) {
            Log.i(TAG, "clearRect failed: " + t);
        } finally {
            selfDraw = false;
        }
    }

    /** 只把路径 path 围住的区域擦成透明。 */
    private static void clearPath(android.graphics.Canvas c, android.graphics.Path path) {
        selfDraw = true;
        try {
            c.save();
            c.clipPath(path);
            c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);
            c.restore();
        } catch (Throwable t) {
            Log.i(TAG, "clearPath failed: " + t);
        } finally {
            selfDraw = false;
        }
    }

    /** 把 r 区域擦成透明，再按玻璃区域（圆角）补画底色。r == null 表示整个画布。 */
    private static void glassPatch(android.graphics.Canvas c, RectF r) {
        // HyperOS 玻璃是画在 InputView 自己的 RenderNode 里的，擦透明会把玻璃一起擦掉：只跳过原来的底板
        if (hyperGlassOn && c.isHardwareAccelerated()) return;
        selfDraw = true;
        try {
            c.save();
            if (r != null) c.clipRect(r);
            c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);
            View g = glassStatic == null ? null : glassStatic.get();
            View v = cur;
            if (g != null && v != null && Color.alpha(tintColor) > 0) {
                int[] a = new int[2], b = new int[2];
                v.getLocationInWindow(a);
                g.getLocationInWindow(b);
                float dx = b[0] - a[0] + v.getScrollX(), dy = b[1] - a[1] + v.getScrollY();
                float rr = tintRadius;
                android.graphics.Path path = new android.graphics.Path();
                path.addRoundRect(new RectF(dx, dy, dx + g.getWidth(), dy + g.getHeight()),
                        new float[]{rr, rr, rr, rr, 0, 0, 0, 0}, android.graphics.Path.Direction.CW);
                tintPaint.setColor(tintColor);
                c.drawPath(path, tintPaint);
            }
            c.restore();
        } catch (Throwable t) {
            Log.i(TAG, "glassPatch failed: " + t);
        } finally {
            selfDraw = false;
        }
    }

    /** 一次绘制指令的目标区域（画布坐标）；drawColor/drawPaint 返回 null（整个画布）。 */
    private static RectF opRect(String op, Object[] a) {
        try {
            switch (op) {
                case "drawColor": case "drawPaint": case "drawARGB": case "drawRGB":
                    return null;
                case "drawPath":
                    if (a.length > 0 && a[0] instanceof android.graphics.Path) {
                        RectF r = new RectF();
                        ((android.graphics.Path) a[0]).computeBounds(r, true);
                        return r;
                    }
                    return null;
                default:
                    for (int i = a.length - 1; i >= 0; i--) {
                        if (a[i] instanceof RectF) return new RectF((RectF) a[i]);
                        if (a[i] instanceof android.graphics.Rect) return new RectF((android.graphics.Rect) a[i]);
                    }
                    if (op.equals("drawBitmap") && a.length >= 3 && a[0] instanceof android.graphics.Bitmap
                            && a[1] instanceof Float) {
                        android.graphics.Bitmap bm = (android.graphics.Bitmap) a[0];
                        float l = (Float) a[1], t = (Float) a[2];
                        return new RectF(l, t, l + bm.getWidth(), t + bm.getHeight());
                    }
                    if (a.length >= 5 && a[0] instanceof Float && a[2] instanceof Float) {
                        return new RectF((Float) a[0], (Float) a[1], (Float) a[2], (Float) a[3]);
                    }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

        static volatile boolean keyIos = true;
    static volatile boolean nightNow = true;
    static volatile float keyRadiusPx = 0f;

    /** 将豆包的灰色键面转换为 iOS 26 风格：浅色白键，深色使用低透明度白色叠加。 */
    private static int iosKeyColor() {
        return (Math.round((nightNow ? keyDark : keyLight) * 255) << 24) | 0xFFFFFF;
    }

    static volatile float keyDark = 0.16f;   // 深色模式按键 = 白色这么多不透明度叠在底色上（iOS 是 #212121 底上的 #454545 键）
    static volatile float keyLight = 1f;     // 浅色模式白键不透明度（1 = iOS 的纯白）
    // 豆包文字对齐微信：字号缩放、描边加粗（字号的比例）、候选字改实黑。默认值按截图量出来。
    // 按键文字字号：9 键 ×0.95（豆包比微信大 5%），26 键的单个字母 ×1.04（比微信小 4%），26 键其余文字本来就一样大
    static volatile float lblScale9 = 0.95f, lblScale26 = 1.04f, lblBold = 0.008f, candScale = 0.96f, candBold = 0.006f;
    static RectF lastFace;               // 豆包最近画的一个键面（区分按键描边和分隔线）

    private static boolean sameRect(RectF a, RectF b) {
        return a != null && b != null && Math.abs(a.left - b.left) < 3 && Math.abs(a.top - b.top) < 3
                && Math.abs(a.right - b.right) < 3 && Math.abs(a.bottom - b.bottom) < 3;
    }

    static volatile boolean layout26;    // 豆包当前是不是 26 键（按画出来的键形判断）
    // 用 WE 字体时含拉丁字母/数字的文字的字号缩放（9 键按键、26 键按键、候选字）；中文还用上面的 lblScale9 / 1 / candScale
    static volatile float lblScale9We = 1f, lblScale26We = 1.08f, digitScaleWe = 1.12f, symScaleWe = 1.03f, lblSpacing9We = 0.09f,
            candScaleWe = 1f, candBoldWe = 0.006f;
    static volatile boolean dbWeFont = true;
    private static volatile String weSrc;
    private static volatile android.graphics.Typeface weTf;
    private static volatile String weB64;

    /** 微信输入法的 WE 字体（设置界面读出来的 Base64），中文等没有的字回落到系统 sans-serif；没有就返回 null。 */
    private static android.graphics.Typeface weTypeface() {
        String b = weB64;
        if (b == null || b.isEmpty()) return null;
        if (b.equals(weSrc)) return weTf;
        weSrc = b;
        weTf = null;
        try {
            byte[] data = android.util.Base64.decode(b, android.util.Base64.DEFAULT);
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocateDirect(data.length);
            buf.put(data).flip();
            android.graphics.fonts.Font font = new android.graphics.fonts.Font.Builder(buf).build();
            android.graphics.fonts.FontFamily fam = new android.graphics.fonts.FontFamily.Builder(font).build();
            weTf = new android.graphics.Typeface.CustomFallbackBuilder(fam).setSystemFallback("sans-serif").build();
            log("WE font loaded: " + data.length + " bytes");
        } catch (Throwable t) {
            log("WE font failed: " + t);
        }
        return weTf;
    }

    private static CharSequence text(Object t) {
        if (t instanceof char[]) return new String((char[]) t);
        return t instanceof CharSequence ? (CharSequence) t : "";
    }

    /** 含半角字符（字母、数字、ASCII 符号）：这些用 WE 字体画；全角标点和中文留给系统字体。 */
    private static boolean hasAscii(Object t) {
        CharSequence cs = text(t);
        for (int i = 0; i < cs.length(); i++) if (cs.charAt(i) > 0x20 && cs.charAt(i) < 0x7F) return true;
        return false;
    }

    private static boolean hasLetter(CharSequence cs) {
        for (int i = 0; i < cs.length(); i++) {
            char c = cs.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') return true;
        }
        return false;
    }

    private static boolean isDigits(CharSequence cs) {
        if (cs.length() == 0) return false;
        for (int i = 0; i < cs.length(); i++) if (cs.charAt(i) < '0' || cs.charAt(i) > '9') return false;
        return true;
    }

    /** 单个拉丁字母（26 键的字母键）。 */
    private static boolean isLetter(Object t) {
        if (t instanceof char[]) t = new String((char[]) t);
        if (!(t instanceof CharSequence) || ((CharSequence) t).length() != 1) return false;
        char c = ((CharSequence) t).charAt(0);
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }
    static volatile boolean candBlack = true;
    static int textLog;

    /** drawText(String, x, y, p) / (String|CharSequence, start, end, x, y, p) / (char[], index, count, x, y, p) 的文字宽度。 */
    private static float measure(Paint pt, Object[] a) {
        Object t = a[0];
        if (a.length == 4 && t instanceof String) return pt.measureText((String) t);
        if (a.length == 6 && a[1] instanceof Integer && a[2] instanceof Integer) {
            int x = (Integer) a[1], y = (Integer) a[2];
            if (t instanceof char[]) return pt.measureText((char[]) t, x, y);
            if (t instanceof String) return pt.measureText((String) t, x, y);
            if (t instanceof CharSequence) return pt.measureText((CharSequence) t, x, y);
        }
        return 0f;
    }

    /** 豆包的删除/回车等图标是图标字体里私用区（U+E000–U+F8FF）的字，不加粗（加粗后删除键里的 × 会糊）。 */
    private static boolean isIconText(Object t) {
        if (t instanceof char[]) t = new String((char[]) t);
        if (!(t instanceof CharSequence)) return false;
        CharSequence cs = (CharSequence) t;
        for (int i = 0; i < cs.length(); i++) {
            char c = cs.charAt(i);
            if (c >= 0xE000 && c <= 0xF8FF || Character.isSurrogate(c)) return true;
        }
        return false;
    }

    /** drawRoundRect(RectF, rx, ry, paint) 或 (l, t, r, b, rx, ry, paint)：把较小的圆角放大到设置值。 */
    private static void setKeyRadius(Object[] a, float[] wh) {
        int ix = a.length >= 4 && a[0] instanceof RectF ? 1 : a.length >= 7 ? 4 : -1;
        if (ix < 0 || !(a[ix] instanceof Float) || !(a[ix + 1] instanceof Float)) return;
        float rx = (Float) a[ix];
        if (rx >= 40f) return;                                  // 原本就很圆（候选栏圆形按钮等）
        float r = Math.min(keyRadiusPx, Math.min(wh[0], wh[1]) / 2f);
        a[ix] = r;
        a[ix + 1] = r;
    }

    private static Paint lastPaint(Object[] a) {
        for (int i = a.length - 1; i >= 0; i--) if (a[i] instanceof Paint) return (Paint) a[i];
        return null;
    }

    /** 低饱和度（灰/白/黑）颜色。 */
    private static boolean isGray(int c) {
        int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
        return Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) < 24;
    }

    /** 估算一次绘制指令的覆盖尺寸 [w, h]；算不出来返回 null。 */
    private static float[] opSize(String op, Object[] a) {
        try {
            switch (op) {
                case "drawColor": case "drawPaint": case "drawARGB": case "drawRGB":
                    return new float[]{ownerW, ownerH};
                case "drawRect": case "drawRoundRect": case "drawDoubleRoundRect": case "drawPatch":
                case "drawBitmap": {
                    for (int i = a.length - 1; i >= 0; i--) {   // 最后一个 Rect/RectF = 目标区域
                        if (a[i] instanceof RectF) return new float[]{((RectF) a[i]).width(), ((RectF) a[i]).height()};
                        if (a[i] instanceof android.graphics.Rect) {
                            android.graphics.Rect r = (android.graphics.Rect) a[i];
                            return new float[]{r.width(), r.height()};
                        }
                    }
                    if (op.equals("drawBitmap") && a.length >= 3 && a[0] instanceof android.graphics.Bitmap
                            && a[1] instanceof Float) {
                        android.graphics.Bitmap b = (android.graphics.Bitmap) a[0];
                        return new float[]{b.getWidth(), b.getHeight()};
                    }
                    if (a.length >= 5 && a[0] instanceof Float && a[2] instanceof Float) {
                        return new float[]{(Float) a[2] - (Float) a[0], (Float) a[3] - (Float) a[1]};
                    }
                    return null;
                }
                case "drawPath":
                    if (a.length > 0 && a[0] instanceof android.graphics.Path) {
                        RectF r = new RectF();
                        ((android.graphics.Path) a[0]).computeBounds(r, true);
                        return new float[]{r.width(), r.height()};
                    }
                    return null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------------
    // 套玻璃
    // ---------------------------------------------------------------------------------------------
    private static View imeRoot(InputMethodService ims) {
        try {
            Dialog d = ims.getWindow();
            Window w = d == null ? null : d.getWindow();
            return w == null ? null : w.getDecorView();
        } catch (Throwable t) {
            return null;
        }
    }

    private void safeApply(InputMethodService ims, View decor) {
        try {
            boolean enable = "1".equals(prop(Config.ENABLE));
            if (!enable) {
                disable(ims, decor);
                return;
            }
            skipEnabled = "1".equals(prop(Config.SKIP));
            keyAlpha = clamp(f(Config.KEY_ALPHA), 0f, 1f);
            keyIos = "ios".equals(prop(Config.KEY_STYLE));
            keyLight = clamp(f(Config.KEY_LIGHT), 0.1f, 1f);
            keyDark = clamp(f(Config.KEY_DARK), 0.02f, 1f);
            dbWeFont = "1".equals(prop(Config.DOUBAO_WE_FONT));
            weB64 = prop(Config.WE_FONT, "");
            nightNow = isNight(ims);
            keyRadiusPx = Math.max(0f, f(Config.KEY_RADIUS)) * ims.getResources().getDisplayMetrics().density;
            apply(ims, decor);
            invalidateAll(decor);
        } catch (Throwable t) {
            log("apply failed: " + Log.getStackTraceString(t));
        }
    }

    /** 关闭：撤掉玻璃、底色，恢复被隐藏的皮肤层和按键。 */
    private void disable(InputMethodService ims, View decor) throws Throwable {
        skipEnabled = false;
        keyAlpha = 1f;
        keyIos = false;
        tintColor = 0;
        logoOn = false;
        keyRadiusPx = 0f;
        if (!active) return;
        active = false;
        View glass = glassRef == null ? null : glassRef.get();
        if (glass != null) {
            glass.setBackground(null);
            glass.setForeground(null);
            View eh = edgeHostRef == null ? null : edgeHostRef.get();
            if (eh != null) eh.setForeground(null);
            glass.setClipToOutline(false);
            glass.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
            clearHyperBlur(glass);
        }
        for (WeakReference<View> r : insetViews) {
            View v = r.get();
            if (v != null) { v.setTranslationX(0f); v.setTranslationY(0f); }
        }
        insetViews.clear();
        invalidateAll(decor);
        log("disabled");
    }

    private void apply(InputMethodService ims, View decor) throws Throwable {
        View inputArea = decor.findViewById(android.R.id.inputArea);
        View inputView = (inputArea instanceof ViewGroup && ((ViewGroup) inputArea).getChildCount() > 0)
                ? ((ViewGroup) inputArea).getChildAt(0) : null;
        View glassView = inputArea != null ? inputArea : decor;
        // 豆包的 inputArea 铺满整个屏幕，键盘是里面贴底的子视图：这时用子视图当玻璃区域
        if (inputView != null && inputView.getHeight() > 0 && glassView.getHeight() > inputView.getHeight() * 1.2f) {
            glassView = inputView;
        }
        if (glassView.getWidth() == 0 || glassView.getHeight() == 0) return;

        // 1) 去掉不透明的皮肤背景，让玻璃露出来
        for (View v = inputView; v != null && v != decor; ) {
            if (v.getBackground() != null) v.setBackground(null);
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        boolean night = isNight(ims);
        lastNight = night;
        candPadF = 0.55f;
        candGapF = 1.6f;
        if (candClass == null) {
            try {
                candClass = Class.forName("com.bytedance.common_biz.tool_bar.view.widgets.CandidateItemView",
                        false, ims.getClass().getClassLoader());
            } catch (Throwable t) { log("CandidateItemView not found: " + t); }
        }
        float density = ims.getResources().getDisplayMetrics().density;
        float radiusPx = Math.max(0f, f(Config.RADIUS)) * density;

        // 拼音行（候选栏左上角的 HorizontalScrollView）紧贴键盘左上角，圆角后会露在外面 -> 按圆角往里收
        final float insetR = radiusPx, insetDy = Math.round(clamp(f(Config.COMPOSE_DY_DOUBAO), -8f, 24f) * density);
        insetCornerRows(inputView, glassView, insetR, insetDy, density);
        // 拼音行可能在键盘大小不变的情况下才出现（豆包：候选栏里从隐藏变成显示），所以每次布局后都再检查一次
        if (inputView != null) {
            final View iv = inputView, gv = glassView;
            final float d = density;
            android.view.ViewTreeObserver.OnGlobalLayoutListener old = cornerListeners.get(iv);
            if (old != null) iv.getViewTreeObserver().removeOnGlobalLayoutListener(old);
            android.view.ViewTreeObserver.OnGlobalLayoutListener l = () -> {
                if (active) insetCornerRows(iv, gv, insetR, insetDy, d);
            };
            cornerListeners.put(iv, l);
            iv.getViewTreeObserver().addOnGlobalLayoutListener(l);
        }

        // 2) 玻璃之上的圆角底色：控制背景不透明度（可读性）
        int base = color(night ? Config.BG_DARK : Config.BG_LIGHT);
        int alpha = Math.round(clamp(f(Config.BG_ALPHA), 0f, 1f) * 255);
        GradientDrawable tint = new GradientDrawable();
        tint.setColor((base & 0x00FFFFFF) | (alpha << 24));
        tint.setCornerRadii(new float[]{radiusPx, radiusPx, radiusPx, radiusPx, 0, 0, 0, 0});
        glassView.setBackground(tint);
        tintColor = (base & 0x00FFFFFF) | (alpha << 24);
        tintRadius = radiusPx;
        glassW = glassView.getWidth();
        glassStatic = new WeakReference<>(glassView);
        // iOS 的玻璃顶边：一条顺着圆角的亮线，下面一层约 20px 往下淡出的光（截图取色反推的强度）
        // 豆包的 InputView 自己画完前景后还会在最上面几像素再画一层（把亮线和暗轮廓盖掉），
        // 所以豆包画在外面一层（铺满屏幕的 inputArea）的前景上，按 InputView 的位置画
        View edgeHost = glassView.getParent() instanceof android.widget.FrameLayout
                ? (View) glassView.getParent() : glassView;
        View oldHost = edgeHostRef == null ? null : edgeHostRef.get();
        if (oldHost != null && oldHost != edgeHost) oldHost.setForeground(null);
        if (edgeHost != glassView) glassView.setForeground(null);
        edgeHost.setForeground("1".equals(prop(Config.EDGE)) ? new EdgeGlow(glassView, edgeHost, radiusPx, night, density) : null);
        edgeHostRef = new WeakReference<>(edgeHost);
        // 豆包的语音面板等自带直角背景，会盖出键盘的圆角：把整个键盘区域按顶部圆角裁剪
        final float rr = radiusPx;
        if (rr > 0) {
            glassView.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View v, android.graphics.Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight() + Math.round(rr), rr);
                }
            });
            glassView.setClipToOutline(true);
        } else {
            glassView.setClipToOutline(false);
        }
        glassView.invalidateOutline();

        applyLogo(inputView, night);

        // 3) HyperOS 系统液态玻璃；不支持时退回 HyperOS 普通背景模糊。
        if (hasHyperBlur()) {
            if (!applyHyperGlass(glassView, night)) applyHyperBlur(glassView);
        } else {
            log("HyperOS blur API unavailable; using tint fallback");
        }
        glassRef = new WeakReference<>(glassView);
        active = true;
        if (!layoutHooked.containsKey(glassView)) {
            layoutHooked.put(glassView, Boolean.TRUE);
            // 键盘高度/位置变化（候选展开、切换布局、横竖屏）时重新设置玻璃区域
            glassView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (l != ol || t != ot || r != or || b != ob) v.post(() -> safeApply(ims, decor));
            });
        }
    }

    private static Boolean hyperBlur;

    static boolean hasHyperBlur() {
        if (hyperBlur == null) {
            try { View.class.getMethod("setMiBackgroundBlurMode", int.class); hyperBlur = true; } catch (Throwable t) { hyperBlur = false; }
        }
        return hyperBlur;
    }

    /**
     * HyperOS（小米）的背景模糊：View.setMiBackgroundBlurMode / setMiBackgroundBlurRadius / setMiViewBlurMode
     * 参数与 miuix 的 MiuiBlurUtils 一致，使用系统隐藏接口。
     */
    private void applyHyperBlur(View v) {
        try {
            int radius = Math.round(Math.max(0f, f(Config.BLUR)));
            View.class.getMethod("setMiBackgroundBlurMode", int.class).invoke(v, 1);
            View.class.getMethod("setMiBackgroundBlurRadius", int.class).invoke(v, Math.min(400, radius));
            try { View.class.getMethod("clearMiBackgroundBlendColor").invoke(v); } catch (Throwable ignored) {}
            log("hyper blur radius=" + radius);
        } catch (Throwable t) {
            log("hyper blur failed: " + t);
        }
    }

    private static ClassLoader miuixLoader;
    private static volatile boolean hyperGlassOn, lastNight;
    static volatile Class<?> candClass;
    static volatile float candPadF = 0.55f;
    static volatile float candGapF = 1.6f;
    /** 豆包面板里铺满整宽的纯色底（工具栏、功能菜单的标题栏和内容区）。 */
    private static final java.util.Set<String> PANEL_BG_IDS = new java.util.HashSet<>(java.util.Arrays.asList(
            "native_candidate_bar", "toolbox_header_container", "toolbox_content_container"));
    private static final WeakHashMap<Drawable, Boolean> ourTabBgs = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> styledTabBars = new WeakHashMap<>();

    /**
     * 豆包表情分类栏：栏底去掉（露出键盘底色）；每个分类按钮的底换成「选中时一个内缩的圆角胶囊（按键色），没选中时透明」。
     * 豆包重建按钮时（布局变化）再换一遍。只在 iOS 配色下做。
     */
    private static void styleEmojiTabs(View bar) {
        if (!keyIos) return;
        bar.setBackground(null);
        restyleTabs(bar, 0);
        if (styledTabBars.containsKey(bar)) return;
        styledTabBars.put(bar, Boolean.TRUE);
        bar.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (keyIos && skipEnabled) restyleTabs(bar, 0);
        });
    }

    private static void restyleTabs(View v, int depth) {
        if (!(v instanceof ViewGroup) || depth > 3) return;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            Drawable d = c.getBackground();
            if (d != null && !ourTabBgs.containsKey(d)) {
                if (c.getClass().getName().endsWith("TabLayout$TabView")) c.setBackground(null);
                else if (!c.getClass().getName().endsWith("TabLayout$SlidingTabIndicator")) c.setBackground(tabPill());
            }
            restyleTabs(c, depth + 1);
        }
        // 分类栏左边单独的「最近使用」按钮（btn_history），选中时一样是贴边方块
        if (depth == 0 && v.getParent() instanceof ViewGroup) {
            ViewGroup pg = (ViewGroup) v.getParent();
            for (int i = 0; i < pg.getChildCount(); i++) {
                View c = pg.getChildAt(i);
                Drawable d = c.getBackground();
                if (!"btn_history".equals(idName(c))) continue;
                if (d != null && !ourTabBgs.containsKey(d)) c.setBackground(tabPill());
                // 它固定在分类栏左端、盖在分类栏上面；原来靠不透明底挡住滑过来的分类，换成透明底以后会叠在一起。
                // 把分类栏左边被它盖住的那段裁掉，分类滑到它旁边就消失
                int edge = c.getVisibility() == View.VISIBLE ? c.getRight() - v.getLeft() : 0;
                android.graphics.Rect cb = v.getClipBounds();
                if (edge > 0 && edge < v.getWidth() && c.getTop() < v.getBottom() && c.getBottom() > v.getTop()) {
                    if (cb == null || cb.left != edge || cb.right != v.getWidth() || cb.bottom != v.getHeight())
                        v.setClipBounds(new android.graphics.Rect(edge, 0, v.getWidth(), v.getHeight()));
                } else if (cb != null) {
                    v.setClipBounds(null);
                }
            }
        }
    }

    /** 分类按钮的底：选中时内缩的圆角胶囊（按键色），没选中时透明。 */
    private static Drawable tabPill() {
        GradientDrawable pill = new GradientDrawable();
        int t = iosKeyColor();
        pill.setColor((t & 0x00FFFFFF) | (Math.round(Color.alpha(t) * keyAlpha) << 24));
        pill.setCornerRadius(10000f);
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_selected},
                new android.graphics.drawable.InsetDrawable(pill, 0.1f, 0.14f, 0.1f, 0.14f));
        sl.addState(new int[0], new ColorDrawable(Color.TRANSPARENT));
        ourTabBgs.put(sl, Boolean.TRUE);
        return sl;
    }

    private static RectF ovalRect(Object[] a) {
        if (a.length >= 1 && a[0] instanceof RectF) return new RectF((RectF) a[0]);
        if (a.length >= 4 && a[0] instanceof Float) return new RectF((Float) a[0], (Float) a[1], (Float) a[2], (Float) a[3]);
        return null;
    }

    /**
     * 豆包按住说话「松手结束」那块深色椭圆在键盘底栏里的延续：挂在玻璃视图（豆包的 InputView）的叠加层上，
     * 只画在椭圆视图底边以下、玻璃视图以内的那一段，颜色和不透明度跟椭圆一样（含椭圆视图及其外层的透明度）。
     * 椭圆视图不显示时不画；每帧绘制前检查一次位置、显示状态有没有变，变了才重画。
     */
    static final class ArcExt extends Drawable {
        private static WeakReference<View> ellipse = new WeakReference<>(null);
        private static final RectF oval = new RectF();
        private static int color;
        private static ArcExt inst;
        private static WeakReference<View> host = new WeakReference<>(null);
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] a = new int[2], b = new int[2];
        private String lastSig = "";

        static void update(View ev, RectF o, int c) {
            boolean changed = ellipse.get() != ev || !oval.equals(o) || color != c;
            ellipse = new WeakReference<>(ev);
            oval.set(o);
            color = c;
            View g = glassStatic == null ? null : glassStatic.get();
            if (g == null) return;
            if (inst == null || host.get() != g) {
                if (inst != null && host.get() != null) host.get().getOverlay().remove(inst);
                inst = new ArcExt();
                host = new WeakReference<>(g);
                g.getOverlay().add(inst);
                final ArcExt me = inst;
                g.getViewTreeObserver().addOnPreDrawListener(() -> {
                    if (inst == me) me.checkChanged();
                    return true;
                });
                changed = true;
            }
            inst.setBounds(0, 0, g.getWidth(), g.getHeight());
            if (changed) inst.invalidateSelf();
        }

        private String signature() {
            View ev = ellipse.get(), g = host.get();
            if (ev == null || g == null || !ev.isShown() || !skipEnabled) return "hidden";
            ev.getLocationInWindow(a);
            g.getLocationInWindow(b);
            return (a[0] - b[0]) + "," + (a[1] - b[1]) + "," + ev.getHeight() + "," + g.getWidth() + "x" + g.getHeight() + "," + chainAlpha(ev, g);
        }

        void checkChanged() {
            String sig = signature();
            if (!sig.equals(lastSig)) invalidateSelf();
        }

        private static float chainAlpha(View v, View stop) {
            float al = 1f;
            for (View x = v; x != null && x != stop; x = x.getParent() instanceof View ? (View) x.getParent() : null) al *= x.getAlpha();
            return al;
        }

        @Override public void draw(android.graphics.Canvas c) {
            lastSig = signature();
            if ("hidden".equals(lastSig)) return;
            View ev = ellipse.get(), g = host.get();
            if (ev == null || g == null) return;
            setBounds(0, 0, g.getWidth(), g.getHeight());
            float dx = a[0] - b[0], dy = a[1] - b[1];
            float top = dy + ev.getHeight();
            if (top >= g.getHeight()) return;
            int al = Math.round(Color.alpha(color) * chainAlpha(ev, g));
            paint.setColor((color & 0x00FFFFFF) | (al << 24));
            boolean old = selfDraw;
            selfDraw = true;
            c.save();
            try {
                c.clipRect(0, top, g.getWidth(), g.getHeight());
                c.drawOval(oval.left + dx, oval.top + dy, oval.right + dx, oval.bottom + dy, paint);
            } finally {
                c.restore();
                selfDraw = old;
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** 豆包表情页底部的分类栏：Emoji 页 emoji_tab、颜文字页 kaomoji_tab 等，都是名字以 _tab 结尾的 TabLayout。 */
    private static boolean isEmojiTabBar(View v) {
        return v.getClass().getName().endsWith("tabs.TabLayout") && idName(v).endsWith("_tab");
    }

    /** v 往上 depth 层以内有没有资源名是 id 的视图。 */
    private static boolean insideId(View v, String id, int depth) {
        android.view.ViewParent q = v.getParent();
        for (int i = 0; i < depth && q instanceof View; i++, q = q.getParent()) {
            if (id.equals(idName((View) q))) return true;
        }
        return false;
    }

    /** 视图 id 的资源名（缓存；豆包的资源包名和应用包名不同，getIdentifier 查不到，只能反查）。 */
    private static final HashMap<Integer, String> idNames = new HashMap<>();
    static String entryName(View v) {
        try {
            return v.getId() == View.NO_ID ? null : v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String idName(View v) {
        int id = v.getId();
        if (id == View.NO_ID) return "";
        String n = idNames.get(id);
        if (n == null) {
            try { n = v.getResources().getResourceEntryName(id); } catch (Throwable t) { n = ""; }
            idNames.put(id, n);
        }
        return n;
    }
    private static java.lang.reflect.Method adapterPosM;

    /** RecyclerView 里子 View 的位置（RecyclerView.getChildAdapterPosition）；不是 RecyclerView 或取不到时返回 -1。 */
    private static int adapterPos(View rv, View child) {
        try {
            java.lang.reflect.Method m = adapterPosM;
            if (m == null || m.getDeclaringClass() != rv.getClass() && !m.getDeclaringClass().isInstance(rv)) {
                m = rv.getClass().getMethod("getChildAdapterPosition", View.class);
                adapterPosM = m;
            }
            return (Integer) m.invoke(rv, child);
        } catch (Throwable t) {
            return -1;
        }
    }
    private static final WeakHashMap<View, int[]> candPads = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> overlayGlassed = new WeakHashMap<>();
    /** 画过键面的视图（键盘本体），不是盖在键盘上的面板。 */
    private static final WeakHashMap<View, Boolean> keyOwners = new WeakHashMap<>();

    /**
     * HyperOS 玻璃模式下，盖在键盘上的面板（豆包点左上角出来的功能菜单、按住说话、翻译等）原来的整块底色被跳过了，下面的按键会透出来。
     * 给这种面板铺一层不透明的底色，颜色按面板在键盘里的位置取键盘玻璃实测的上下渐变（OverlayBg），看起来和周围的玻璃是同一块。
     * （以前给面板自己再挂一层玻璃 + 85% 底色：面板玻璃自己的明暗和键盘那块对不上，下面的按键也会透一点出来）
     * 只铺「盖住键盘一半以上高度」的最外层面板；候选栏这种不盖按键的条、已经铺过的面板里面的子视图都不铺。
     */
    /** c 是否画在别的内容之上：从 c 往上到 root，某一层前面有可见的、和它重叠的兄弟视图。 */
    private static boolean drawnOverOthers(View c, View root) {
        android.graphics.Rect rc = new android.graphics.Rect(), rs = new android.graphics.Rect();
        for (View v = c; v != null && v != root; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            if (!(v.getParent() instanceof ViewGroup)) break;
            ViewGroup pg = (ViewGroup) v.getParent();
            rc.set(v.getLeft(), v.getTop(), v.getRight(), v.getBottom());
            for (int i = 0; i < pg.getChildCount(); i++) {
                View sib = pg.getChildAt(i);
                if (sib == v) break;
                if (sib.getVisibility() != View.VISIBLE || sib.getWidth() == 0 || sib.getHeight() == 0) continue;
                rs.set(sib.getLeft(), sib.getTop(), sib.getRight(), sib.getBottom());
                if (android.graphics.Rect.intersects(rc, rs) && rs.height() > rc.height() * 0.3f) {
                    return true;
                }
            }
        }
        return false;
    }

    private void overlayGlass(View c) {
        View g = glassRef == null ? null : glassRef.get();
        if (g == null || c == g || overlayGlassed.containsKey(c)) return;
        for (android.view.ViewParent q = c.getParent(); q instanceof View; q = q.getParent()) {
            if (overlayGlassed.containsKey(q)) return;          // 外层已经铺过
        }
        for (android.view.ViewParent q = g.getParent(); q instanceof View; q = q.getParent()) {
            if (q == c) return;                                   // c 是玻璃视图的外层容器
        }
        if (c.getHeight() < g.getHeight() * 0.5f) return;
        if (!drawnOverOthers(c, g)) return;                       // 键盘自己的底板（在按键下面）不铺
        overlayGlassed.put(c, Boolean.TRUE);
        final boolean night = lastNight;
        c.post(() -> {
            // 这一帧画完了：自己画过按键的是键盘本体，不铺。
            if (keyOwners.containsKey(c)) { log("overlay skip (keyboard) " + c.getClass().getName()); return; }
            c.setBackground(new OverlayBg(c, g, night));
            invalidateTree(c);   // 面板里的标题栏等第一帧已经画过（那时还不算在面板里），让它们按新规则重画
            log("overlay bg on " + c.getClass().getName() + " " + c.getWidth() + "x" + c.getHeight());
        });
    }

    private static void invalidateTree(View v) {
        v.invalidate();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) invalidateTree(g.getChildAt(i));
        }
    }

    /** v 是不是铺了 OverlayBg 的面板里面的视图（不含面板本身）。 */
    private static boolean insideOverlay(View v) {
        for (android.view.ViewParent q = v.getParent(); q instanceof View; q = q.getParent()) {
            if (overlayGlassed.containsKey(q)) return ((View) q).getBackground() instanceof OverlayBg;
        }
        return false;
    }

    /**
     * 盖在键盘上的面板的底色：不透明，按面板相对玻璃区域的位置画键盘玻璃的上下渐变。
     * 渐变是在小米 15（HyperOS 4.0）上对着纯黑 / 纯白背景截图取色的（玻璃上半截基本不变，下半截逐渐变亮）。
     * 自己画的这笔不能被底板跳过逻辑拦掉，所以画的时候置 selfDraw。
     */
    static final class OverlayBg extends Drawable {
        private static final float[] POS_DARK = {0f, 0.35f, 0.62f, 0.78f, 1f};
        private static final int[] COL_DARK = {0xFF181818, 0xFF191919, 0xFF1C1C1C, 0xFF1E1E1E, 0xFF202020};
        private static final float[] POS_LIGHT = {0f, 0.31f, 0.52f, 0.72f, 0.93f, 1f};
        private static final int[] COL_LIGHT = {0xFFE1E0E2, 0xFFE2E0E2, 0xFFE5E4E6, 0xFFEBEAEB, 0xFFEFEFF0, 0xFFEFEFF0};
        private final WeakReference<View> panel, glass;
        private final boolean night;
        private final Paint paint = new Paint();
        private final int[] a = new int[2], b = new int[2];
        private int lastOff = Integer.MIN_VALUE, lastH = -1;

        OverlayBg(View panel, View glass, boolean night) {
            this.panel = new WeakReference<>(panel);
            this.glass = new WeakReference<>(glass);
            this.night = night;
        }

        @Override public void draw(android.graphics.Canvas c) {
            View p = panel.get(), g = glass.get();
            int off = 0, h = getBounds().height();
            if (p != null && g != null && g.getHeight() > 0) {
                p.getLocationInWindow(b);
                g.getLocationInWindow(a);
                off = b[1] - a[1];
                h = g.getHeight();
            }
            if (off != lastOff || h != lastH || paint.getShader() == null) {
                lastOff = off; lastH = h;
                paint.setShader(new android.graphics.LinearGradient(0, -off, 0, -off + Math.max(1, h),
                        night ? COL_DARK : COL_LIGHT, night ? POS_DARK : POS_LIGHT, android.graphics.Shader.TileMode.CLAMP));
            }
            boolean old = selfDraw;
            selfDraw = true;
            try {
                c.drawRect(getBounds(), paint);
            } finally {
                selfDraw = old;
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }

    /**
     * HyperOS 的液态玻璃：和 miuix 的 HyperMaterialUtils.applyContainerWithGlass 一样——
     * 背景模糊模式 1、视图模糊模式 1、材质类型 1、玻璃模糊半径（小/大）、setMiGlass(着色器参数)。
     * 着色器参数直接用系统自带 miuix.jar 里的预设（GlassToken.Glass_xxx.toShaderParams()），不用自己猜数值。
     * 玻璃要折射窗口背后的画面，得开「窗口模糊透传」（setPassWindowBlurEnabled），系统只给白名单应用开，
     * 所以在输入法进程里把 ViewRootImpl 的白名单过滤关掉；背景底色保留形状、透明度设 0（玻璃按它的形状画）。
     */
    private boolean applyHyperGlass(View v, boolean night) {
        // 浅色、深色用不同的系统预设（浅色玻璃放在深色模式里会整块发白）
        String name = night ? "Glass_Common_Medium_Regular_Dark" : "Glass_Common_Medium_Thin_High";
        try {
            if (miuixLoader == null) {
                miuixLoader = new dalvik.system.PathClassLoader("/system_ext/framework/miuix.jar", View.class.getClassLoader());
            }
            Class<?> gt = Class.forName("miuix.theme.token.GlassToken", true, miuixLoader);
            Object token = gt.getField(name).get(null);
            float[] params = (float[]) gt.getMethod("toShaderParams").invoke(token);
            Object br = gt.getField("blurRadius").get(token);
            int small = br.getClass().getField("smallBlurRadius").getInt(br);
            int big = br.getClass().getField("bigBlurRadius").getInt(br);
            // 系统只给白名单应用开启窗口背后的画面；每次新建 ViewRootImpl 后都需要重新放开过滤。
            try {
                java.lang.reflect.Field filter = Class.forName("android.view.ViewRootImpl")
                        .getDeclaredField("sIsEnabledPassWindowBlurFilter");
                filter.setAccessible(true);
                filter.setBoolean(null, false);
            } catch (Throwable t) {
                log("pass filter: " + t);
            }
            Object setResult = View.class.getMethod("setPassWindowBlurEnabled", boolean.class).invoke(v, true);
            boolean pass;
            try {
                pass = Boolean.TRUE.equals(View.class.getMethod("getPassWindowBlurEnabled").invoke(v));
            } catch (Throwable t) {
                pass = Boolean.TRUE.equals(setResult);
            }
            // 透传没开成（不在白名单、机型不支持 MiBlur、还没挂到窗口上）：玻璃拿不到背后的画面，只能折射一片黑，
            // 浅色模式下整块键盘变成深灰。退回普通的系统模糊
            if (!pass) {
                log("hyper glass needs pass window blur; fall back to plain blur");
                hyperGlassOn = false;
                return false;
            }
            View.class.getMethod("setMiBackgroundBlurMode", int.class).invoke(v, 1);
            View.class.getMethod("setMiViewBlurMode", int.class).invoke(v, 1);
            View.class.getMethod("setMiViewMaterialType", int.class).invoke(v, 1);
            View.class.getMethod("setMiGlassBlurRadius", int.class, int.class).invoke(v, small, big);
            View.class.getMethod("setMiGlass", float[].class).invoke(v, (Object) params);
            View.class.getMethod("setMiBlurWinType", int.class).invoke(v, 1);
            if (v.getBackground() != null) v.getBackground().mutate().setAlpha(0);
            hyperGlassOn = true;
            log("hyper glass " + name + " params=" + params.length + " blur=" + small + "/" + big);
            return true;
        } catch (Throwable t) {
            log("hyper glass failed: " + t);
            return false;
        }
    }

    private static void clearHyperBlur(View v) {
        hyperGlassOn = false;
        if (!hasHyperBlur()) return;
        try {
            View.class.getMethod("setMiBackgroundBlurMode", int.class).invoke(v, 0);
            try { View.class.getMethod("clearMiBackgroundBlendColor").invoke(v); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把落在左上角圆角范围内的横向滚动行（拼音/编码行）往右平移，避免文字跑到圆角外面。
     * 整行往下移 dy（默认 2dp）后，文字顶部离边约 35px，圆弧在这个高度的水平侵入量约为半径的 0.15 倍，
     * 行内自带约 18px 左边距，所以平移半径的 0.35 倍（22dp 圆角 ≈ 26px）就够，再多看起来太靠右。
     */
    private void insetCornerRows(View inputView, View glassView, float radiusPx, float dy, float density) {
        if (inputView == null) return;
        List<View> rows = new ArrayList<>();
        // 判定范围：左边在圆角内（至少 16dp），顶边在 16dp 内（候选栏在拼音行下面约 22dp，不会被选中）
        float zone = 16f * density;
        findCornerRows(inputView, glassView, Math.max(radiusPx, zone), zone, rows, 0);
        float dx = Math.round(radiusPx * 0.35f);
        for (View v : rows) {
            if (v.getTranslationX() != dx) v.setTranslationX(dx);
            if (v.getTranslationY() != dy) v.setTranslationY(dy);
            boolean tracked = false;
            for (WeakReference<View> r : insetViews) if (r.get() == v) { tracked = true; break; }
            if (!tracked) insetViews.add(new WeakReference<>(v));
        }
    }

    private static void findCornerRows(View v, View glassView, float maxLeft, float maxTop, List<View> out, int depth) {
        if (depth > 20 || v.getVisibility() == View.GONE) return;   // 豆包的拼音行在 InputView 下第 13 层
        if (v instanceof android.widget.HorizontalScrollView) {
            int[] a = new int[2], g = new int[2];
            v.getLocationInWindow(a);
            glassView.getLocationInWindow(g);
            // 位置要减去已有的平移量，否则第二次调用时会因为已经右移而判断不到
            float left = a[0] - g[0] - v.getTranslationX();
            float top = a[1] - g[1] - v.getTranslationY();
            if (left < maxLeft && top < maxTop) out.add(v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup gr = (ViewGroup) v;
            for (int i = 0; i < gr.getChildCount(); i++) findCornerRows(gr.getChildAt(i), glassView, maxLeft, maxTop, out, depth + 1);
        }
    }

    // 豆包左上角 Logo 换成单色小米标识。
    static volatile boolean logoOn = false;
    static volatile Drawable logoDrawable;
    private static final WeakHashMap<android.widget.ImageView, Boolean> logoSpots = new WeakHashMap<>();
    private static final int TAG_ORIG = 0x7f0a7a7a;
    private String logoCacheKey;

    private void applyLogo(View inputView, boolean night) {
        logoOn = "xiaomi".equals(prop(Config.LOGO));
        if (!logoOn) return;
        String key = "xiaomi:" + night;
        if (!key.equals(logoCacheKey) || logoDrawable == null) {
            logoDrawable = new CircleLogo(xiaomiLogo(192), night, 0.74f);
            logoCacheKey = key;
        }
        if (inputView != null) inputView.invalidate();
    }

    /**
     * 小米标识（单色）：超椭圆（n=3）的「方圆」底，中间镂空 mi 字母。只用来做透明度遮罩，颜色由 CircleLogo 决定。
     * 坐标按 100×100 设计：字高 36、笔画 8，m 的右上角是圆角，中间一竖不连顶，i 是一整条竖。
     */
    static android.graphics.Bitmap xiaomiLogo(int size) {
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        c.scale(size / 100f, size / 100f);
        android.graphics.Path sq = new android.graphics.Path();
        for (int i = 0; i <= 360; i++) {
            double t = Math.toRadians(i), ct = Math.cos(t), st = Math.sin(t);
            float x = (float) (50 + 50 * Math.signum(ct) * Math.pow(Math.abs(ct), 2.0 / 3.0));
            float y = (float) (50 + 50 * Math.signum(st) * Math.pow(Math.abs(st), 2.0 / 3.0));
            if (i == 0) sq.moveTo(x, y); else sq.lineTo(x, y);
        }
        sq.close();
        android.graphics.Path mi = new android.graphics.Path();
        float o = 1f;   // 整体右移 1，让 mi 居中
        mi.moveTo(22 + o, 68);
        mi.lineTo(22 + o, 32);
        mi.lineTo(46 + o, 32);
        mi.arcTo(new RectF(32 + o, 32, 60 + o, 60), -90, 90);
        mi.lineTo(60 + o, 68);
        mi.lineTo(52 + o, 68);
        mi.lineTo(52 + o, 46);
        mi.arcTo(new RectF(40 + o, 40, 52 + o, 52), 0, -90);
        mi.lineTo(30 + o, 40);
        mi.lineTo(30 + o, 68);
        mi.close();
        mi.addRect(37 + o, 48, 45 + o, 68, android.graphics.Path.Direction.CW);
        mi.addRect(68 + o, 32, 76 + o, 68, android.graphics.Path.Direction.CW);
        sq.op(mi, android.graphics.Path.Op.DIFFERENCE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        c.drawPath(sq, p);
        return bm;
    }

    /** 和工具栏其他按钮一样的圆形底（可选），中间是单色小米标识（深色模式白、浅色模式黑），占 frac 大小。 */
    /**
     * 键盘顶边的玻璃边缘（对照 iOS 26 截图逐像素取色，iOS 是 3 倍图）。iOS 的边缘像一块有厚度的玻璃被上方的光照着：
     * - 亮线：顶边最亮（浅 #FFFFFF / #FBFCFF，深 #464646 / #3D3D3D），绕到圆角上很快变淡，到侧边就没了；
     * - 暗轮廓：顶边很淡（浅 #D2D3D3，深几乎没有），越往圆角侧面越深（浅约亮度 165，深约 9，比页面还暗）；
     * - 亮线下面一层约 20px 往下淡出的光（浅 #F3F4F8 → #E6E7EC → 底色，深 #343434 → #272727 → 底色）。
     * 只画一条均匀的亮线会像「一条线」；顶亮侧暗才有玻璃的厚度感。画在玻璃视图的前景上。
     */
    static final class EdgeGlow extends Drawable {
        // 前景默认画在 padding 里面（FrameLayout 的 foregroundInsidePadding）：豆包的 InputView 顶上有几像素 padding，
        // 边缘会往下错开、最上面几像素画不出来。所以不用 getBounds()，按视图自己的完整大小画
        private final WeakReference<View> view, host;
        private int cw = -1, ch = -1, cx = -1, cy = -1;
        private final float radius, lineW, rimW, glowH;
        private final int lineTop, lineSide, rim;
        private final int[] glow;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), lineP = new Paint(Paint.ANTI_ALIAS_FLAG),
                rimP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path outer = new android.graphics.Path(), inner = new android.graphics.Path();

        EdgeGlow(View v, View host, float radius, boolean night, float density) {
            this.view = new WeakReference<>(v);
            this.host = new WeakReference<>(host);
            this.radius = radius;
            float px = density / 3f;
            lineW = 1.5f * px;
            rimW = 2f * px;
            glowH = 22f * px;
            // 暗轮廓（黑）：顶边 → 圆角侧面
            lineTop = night ? 0x00000000 : 0x12000000;
            lineSide = night ? 0x99000000 : 0x48000000;
            rim = night ? 0x26FFFFFF : 0xEEFFFFFF;
            glow = night ? new int[]{0x17FFFFFF, 0x08FFFFFF, 0x00FFFFFF} : new int[]{0x99FFFFFF, 0x2BFFFFFF, 0x00FFFFFF};
            lineP.setStyle(Paint.Style.STROKE);
            rimP.setStyle(Paint.Style.STROKE);
        }

        private static android.graphics.Path round(android.graphics.Path p, float l, float t, float r, float b, float rad) {
            p.reset();
            p.addRoundRect(new RectF(l, t, r, b), new float[]{rad, rad, rad, rad, 0, 0, 0, 0}, android.graphics.Path.Direction.CW);
            return p;
        }

        private void layout(android.graphics.Rect b) {
            round(outer, b.left, b.top, b.right, b.bottom, radius);
            round(inner, b.left + lineW, b.top + lineW, b.right - lineW, b.bottom, Math.max(0f, radius - lineW));
            float t = b.top, r = Math.max(radius, 4f * rimW);
            int clear = lineSide & 0x00FFFFFF;
            // 暗轮廓：顶边淡 → 圆角下半段最深 → 圆角结束后几像素内消失
            lineP.setStrokeWidth(lineW * 2f);                 // 一半在外面被裁掉，里面正好 lineW
            lineP.setShader(new android.graphics.LinearGradient(0, t, 0, t + r + 6f * lineW,
                    new int[]{lineTop, lineTop, lineSide, lineSide, clear},
                    new float[]{0f, 0.05f, 0.55f, 0.85f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            // 亮线：顶边最亮，绕到圆角上半段就淡掉
            rimP.setStrokeWidth(rimW * 2f);
            rimP.setShader(new android.graphics.LinearGradient(0, t + lineW, 0, t + lineW + r * 0.45f,
                    new int[]{rim, rim, rim & 0x00FFFFFF}, new float[]{0f, Math.min(0.9f, rimW * 2f / (r * 0.45f)), 1f},
                    android.graphics.Shader.TileMode.CLAMP));
            float g0 = t + lineW + rimW;
            fill.setShader(new android.graphics.LinearGradient(0, g0, 0, g0 + glowH, glow,
                    new float[]{0f, 1.5f / 22f, 1f}, android.graphics.Shader.TileMode.CLAMP));
        }

        @Override public void draw(android.graphics.Canvas c) {
            View v = view.get(), h = host.get();
            if (v == null || h == null || v.getWidth() <= 0 || v.getHeight() <= 0) return;
            // 玻璃视图在宿主坐标里的位置（宿主就是它自己时是 0,0）
            int x = 0, y = 0;
            for (View p = v; p != null && p != h; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
                x += p.getLeft() + Math.round(p.getTranslationX());
                y += p.getTop() + Math.round(p.getTranslationY());
            }
            android.graphics.Rect b = new android.graphics.Rect(x, y, x + v.getWidth(), y + v.getHeight());
            if (b.width() != cw || b.height() != ch || x != cx || y != cy) {
                cw = b.width(); ch = b.height(); cx = x; cy = y;
                layout(b);
            }
            c.save();
            c.clipPath(outer);
            c.drawPath(outer, lineP);
            c.clipPath(inner);
            c.drawRect(b.left, b.top + lineW + rimW, b.right, b.top + lineW + rimW + glowH, fill);
            c.drawPath(inner, rimP);
            c.restore();
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(android.graphics.ColorFilter f) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static final class CircleLogo extends Drawable {
        private final android.graphics.Bitmap bm;
        private final boolean night;
        private final float frac;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        CircleLogo(android.graphics.Bitmap bm, boolean night, float frac) {
            this.bm = bm;
            this.night = night;
            this.frac = frac;
            p.setColorFilter(new android.graphics.PorterDuffColorFilter(night ? 0xFFFFFFFF : 0xFF000000,
                    android.graphics.PorterDuff.Mode.SRC_IN));
        }
        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.Rect b = getBounds();
            float size = Math.min(b.width(), b.height());
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            float s = size * frac / Math.max(bm.getWidth(), bm.getHeight());
            int w = Math.max(1, Math.round(bm.getWidth() * s)), h = Math.max(1, Math.round(bm.getHeight() * s));
            // 一次从 192px 缩到几十像素会跳过像素、边缘出锯齿：先对半缩到接近目标大小，再缩到正好的像素数，按 1:1 画
            if (scaled == null || scaled.getWidth() != w || scaled.getHeight() != h) scaled = downscale(bm, w, h);
            c.drawBitmap(scaled, Math.round(cx - w / 2f), Math.round(cy - h / 2f), p);
        }

        private android.graphics.Bitmap scaled;

        private static android.graphics.Bitmap downscale(android.graphics.Bitmap src, int w, int h) {
            android.graphics.Bitmap cur = src;
            while (cur.getWidth() / 2 >= w && cur.getHeight() / 2 >= h) {
                cur = android.graphics.Bitmap.createScaledBitmap(cur, cur.getWidth() / 2, cur.getHeight() / 2, true);
            }
            return android.graphics.Bitmap.createScaledBitmap(cur, w, h, true);
        }
        @Override public int getIntrinsicWidth() { return -1; }
        @Override public int getIntrinsicHeight() { return -1; }
        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private static void hookLogo() {
        hookAll(android.widget.ImageView.class, "onDraw", new Hook() {
            @Override protected void before(Hook.P p) {
                android.widget.ImageView iv = (android.widget.ImageView) p.thisObject;
                Drawable cur = iv.getDrawable();
                if (!logoOn || logoDrawable == null) {
                    // 关掉后恢复豆包原 logo。
                    if (cur instanceof CircleLogo && iv.getTag(TAG_ORIG) instanceof Drawable) {
                        iv.setImageDrawable((Drawable) iv.getTag(TAG_ORIG));
                    }
                    return;
                }
                if (iv.getWidth() == 0 || cur == logoDrawable) return;
                if (cur instanceof CircleLogo) { iv.setImageDrawable(logoDrawable); return; }   // 深浅色切换后换新的
                Boolean spot = logoSpots.get(iv);
                if (spot == null) {
                    spot = isLogoSpot(iv);
                    logoSpots.put(iv, spot);
                }
                if (!spot || cur == null || cur instanceof CircleLogo) return;
                iv.setTag(TAG_ORIG, cur);
                iv.setImageDrawable(logoDrawable);
            }
        });
    }

    /** 豆包工具栏左上角的 #btn_logo。 */
    private static boolean isLogoSpot(android.widget.ImageView v) {
        View g = glassStatic == null ? null : glassStatic.get();
        if (g == null || v.getRootView() != g.getRootView()) return false;
        return "btn_logo".equals(entryName(v));
    }

    private static boolean isNight(InputMethodService ims) {
        return (ims.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private static void invalidateAll(View v) {
        v.invalidate();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) invalidateAll(g.getChildAt(i));
        }
    }

    private String prop(String key) {
        return prop(key, Config.def(key));
    }

    private String prop(String key, String def) {
        String v;
        try {
            if (prefs != null) {
                v = prefs.getString(key, null);
                if (v != null && !v.isEmpty()) return v;
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    private float f(String key) {
        try { return Float.parseFloat(prop(key)); } catch (Throwable t) { return Float.parseFloat(Config.def(key)); }
    }

    private int color(String key) {
        try { return Color.parseColor(prop(key)); } catch (Throwable t) { return Color.parseColor(Config.def(key)); }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static void log(String s) {
        Log.i(TAG, s);
        Main m = self;
        if (m != null) {
            try { m.log(Log.INFO, TAG, s); } catch (Throwable ignored) {}
        }
    }
}
