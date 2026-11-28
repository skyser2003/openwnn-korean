package me.blog.hgl1002.openwnn;

import static org.junit.Assert.*;

import android.content.res.Configuration;
import android.content.Context;
import android.graphics.Insets;
import android.graphics.Rect;
import android.inputmethodservice.InputMethodService;
import android.inputmethodservice.Keyboard;
import android.inputmethodservice.KeyboardView;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.MotionEvent;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputBinding;
import android.widget.FrameLayout;

import androidx.preference.PreferenceManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowDisplay;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowWindowManagerImpl;
import org.robolectric.util.ReflectionHelpers;

import java.util.Collections;

/** The IME's root insets can lag the window manager during a fold/display transition. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {33, 35}, shadows = KeyboardFoldNavigationTest.MetricsWindowManager.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class KeyboardFoldNavigationTest {
    private ServiceController<SebeolHangulIME> controller;
    private SebeolHangulIME ime;
    private View decor;
    private ViewGroup input;
    private BaseInputConnection connection;
    private int width = 800;
    private int height = 1200;
    private int fittedBottomInset;
    private String originalManufacturer;

    @Before
    public void setUp() {
        originalManufacturer = Build.MANUFACTURER;
        MetricsWindowManager.metrics = metrics(800, 1200, 48);
        PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication())
                .edit().clear().putBoolean("initial_launch", false)
                .putBoolean("popup_preview", false).apply();
        controller = Robolectric.buildService(SebeolHangulIME.class).create();
        ime = controller.get();
        InputMethodService.InputMethodImpl method =
                (InputMethodService.InputMethodImpl) ime.onCreateInputMethodInterface();
        // Robolectric has no system-server DisplayArea to attach a real IME token to.
        ReflectionHelpers.callInstanceMethod(ime.getWindow(), "setToken",
                ReflectionHelpers.ClassParameter.from(IBinder.class, new Binder()));
        if (Build.VERSION.SDK_INT == 33) {
            // Android 13 initializes this in the system's initializeInternal IPC; newer
            // versions do it in onCreate. Supply the same unhandled-config policy here.
            ReflectionHelpers.callInstanceMethod(
                    ReflectionHelpers.getField(ime, "mConfigTracker"), "onInitialize",
                    ReflectionHelpers.ClassParameter.from(int.class, 0));
        }
        EditorInfo editor = new EditorInfo();
        editor.inputType = InputType.TYPE_CLASS_TEXT;
        connection = new BaseInputConnection(new View(ime), true);
        method.bindInput(new InputBinding(connection, new Binder(), 0, 0));
        method.startInput(connection, editor);
        Window window = ime.getWindow().getWindow();
        window.setDecorFitsSystemWindows(false);
        ime.showWindow(true);
        ShadowLooper.shadowMainLooper().idle();
        decor = window.getDecorView();
        input = (ViewGroup) ime.onCreateInputView();
        assertTrue(input.isAttachedToWindow());
        dispatchRootInsets(navigation(48));
        layout();
    }

    @After
    public void tearDown() {
        controller.destroy();
        ReflectionHelpers.setStaticField(Build.class, "MANUFACTURER", originalManufacturer);
        MetricsWindowManager.metrics = null;
    }

    @Test
    public void openingAfterFoldReservesNavigationEvenWhenRootInsetsAreEmpty() {
        for (int repeat = 0; repeat < 2; repeat++) {
            ime.hideWindow();
            foldTo(1200, 1600, 64);
            ime.showWindow(true);
            layout();
            assertKeysAboveBottomBar(64);

            ime.hideWindow();
            foldTo(800, 1200, 48);
            ime.showWindow(true);
            layout();
            assertKeysAboveBottomBar(48);
        }
    }

    @Test
    public void foldingWhileKeyboardIsVisibleAlsoReservesNavigation() {
        foldTo(1200, 1600, 64);
        layout();
        assertKeysAboveBottomBar(64);
        foldTo(800, 1200, 48);
        layout();
        assertKeysAboveBottomBar(48);
    }

    @Test
    public void freshRootInsetsDoNotDoubleTheMetricsFallback() {
        foldTo(1200, 1600, 64);
        layout();
        assertKeysAboveBottomBar(64);
        dispatchRootInsets(navigation(64));
        layout();
        assertKeysAboveBottomBar(64);
    }

    @Test
    public void hiddenNavigationDoesNotReserveStableMetricsSpace() {
        foldTo(1200, 1600, 64);
        WindowInsets hidden = new WindowInsets.Builder(navigation(64))
                .setInsets(WindowInsets.Type.navigationBars(), Insets.NONE)
                .setVisible(WindowInsets.Type.navigationBars(), false)
                .build();
        MetricsWindowManager.metrics = new WindowMetrics(new Rect(0, 0, width, height), hidden);
        dispatchRootInsets(hidden);
        layout();
        assertKeysAboveBottomBar(0);
    }

    @Test
    public void windowAlreadyAboveNavigationDoesNotAddAnotherGap() {
        ReflectionHelpers.setStaticField(Build.class, "MANUFACTURER", "samsung");
        foldTo(1200, 1600, 52);
        // Model WindowManager fitting the window above its external navigation bar.
        // The IME's root insets are relative to the fitted frame and remain empty.
        fittedBottomInset = 52;
        dispatchRootInsets(navigation(0));
        layout();
        assertEquals(0, input.getPaddingBottom());
        assertKeysAboveBottomBar(52);

        // A late callback can still describe the old, unfitted window.
        dispatchRootInsets(navigation(52));
        layout();
        assertEquals(0, input.getPaddingBottom());
        assertKeysAboveBottomBar(52);

        fittedBottomInset = 0;
        MetricsWindowManager.metrics = metrics(width, height, 0);
        dispatchRootInsets(navigation(0));
        layout();
        assertEquals(0, input.getPaddingBottom());
        assertKeysAboveBottomBar(0);
    }

    @Test
    public void samsungRecoversVisibleNavigationWhenBothTypedSourcesAreEmpty() {
        ReflectionHelpers.setStaticField(Build.class, "MANUFACTURER", "samsung");
        ime.hideWindow();
        foldTo(1200, 1600, 0);
        ShadowDisplay displayState =
                Shadow.extract(ime.getWindow().getWindow().getWindowManager().getDefaultDisplay());
        displayState.setHeight(height - 52);
        ime.showWindow(true);
        layout();
        assertKeysAboveBottomBar(52);
        tapBottomEdgeOfSpace(52);

        displayState.setHeight(height);
        layout();
        assertKeysAboveBottomBar(0);
    }

    @Test
    @Config(sdk = 35)
    public void samsungWindowClearsNavigationAndReportsEnoughInsetToTheAppAfterFolding()
            throws Exception {
        ReflectionHelpers.setStaticField(Build.class, "MANUFACTURER", "samsung");
        ime.hideWindow();
        // SystemUI still has a bar source even though the IME and metrics report none.
        foldTo(1200, 1600, 0);
        ime.showWindow(true);
        assertEquals(
                0,
                decor.getRootWindowInsets().getInsets(WindowInsets.Type.navigationBars()).bottom);

        WindowManager.LayoutParams attributes = ime.getWindow().getWindow().getAttributes();
        Rect display = new Rect(0, 0, width, height);
        Rect bar = new Rect(0, height - 52, width, height);
        Class<?> layoutType = Class.forName("android.view.WindowLayout");
        Class<?> stateType = Class.forName("android.view.InsetsState");
        Class<?> sourceType = Class.forName("android.view.InsetsSource");
        Class<?> framesType = Class.forName("android.window.ClientWindowFrames");
        fittedBottomInset =
                display.bottom
                        - computeWindowBottom(
                                layoutType,
                                stateType,
                                sourceType,
                                framesType,
                                attributes,
                                display,
                                bar,
                                true);
        layout();
        ShadowLooper.shadowMainLooper().idle();

        MetricsWindowManager windowManager =
                Shadow.extract(ime.getWindow().getWindow().getWindowManager());
        View probe =
                windowManager.getViews().stream()
                        .filter(
                                view ->
                                        view != decor
                                                && view.getLayoutParams()
                                                        instanceof WindowManager.LayoutParams)
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("Navigation probe was not added"));
        assertTrue(probe.isAttachedToWindow());
        WindowManager.LayoutParams probeAttributes =
                (WindowManager.LayoutParams) probe.getLayoutParams();
        assertEquals(0f, probeAttributes.alpha, 0f);
        assertEquals(
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                probeAttributes.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        probe.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1, View.MeasureSpec.EXACTLY));
        probe.layout(0, 0, width, probe.getMeasuredHeight());
        placeWindowAtBottom(
                probe,
                computeWindowBottom(
                        layoutType,
                        stateType,
                        sourceType,
                        framesType,
                        probeAttributes,
                        display,
                        bar,
                        true));
        probe.getViewTreeObserver().dispatchOnPreDraw();
        layout();
        assertAppContentClearsKeyboard(sourceType, display, bar.height());
        assertKeysAboveBottomBar(52);
        tapBottomEdgeOfSpace(52);

        placeWindowAtBottom(
                probe,
                computeWindowBottom(
                        layoutType,
                        stateType,
                        sourceType,
                        framesType,
                        probeAttributes,
                        display,
                        bar,
                        false));
        probe.getViewTreeObserver().dispatchOnPreDraw();
        layout();
        assertAppContentClearsKeyboard(sourceType, display, 0);
        assertKeysAboveBottomBar(0);

        ime.hideWindow();
        assertFalse(windowManager.getViews().contains(probe));
    }

    private <Source> void assertAppContentClearsKeyboard(
            Class<Source> sourceType, Rect display, int navigationHeight)
            throws ReflectiveOperationException {
        InputMethodService.Insets imeInsets = new InputMethodService.Insets();
        ime.onComputeInsets(imeInsets);
        int[] position = new int[2];
        decor.getLocationOnScreen(position);
        // Android's IME source is the window frame inset by the service's contentTopInsets.
        Rect sourceFrame =
                new Rect(
                        position[0],
                        position[1] + imeInsets.contentTopInsets,
                        position[0] + decor.getWidth(),
                        position[1] + decor.getHeight());
        Source source =
                sourceType
                        .getConstructor(int.class, int.class)
                        .newInstance(0, WindowInsets.Type.ime());
        sourceType.getMethod("setVisible", boolean.class).invoke(source, true);
        sourceType.getMethod("setFrame", Rect.class).invoke(source, sourceFrame);
        Insets appImeInsets =
                (Insets)
                        sourceType
                                .getMethod("calculateInsets", Rect.class, boolean.class)
                                .invoke(source, display, false);
        int appContentBottom = display.bottom - Math.max(appImeInsets.bottom, navigationHeight);
        View keys = input.findViewById(R.id.keyboard);
        keys.getLocationOnScreen(position);
        assertEquals(
                "App controls must stop at the top of the keyboard", position[1], appContentBottom);
    }

    private static <Layout, State, Source, Frames> int computeWindowBottom(
            Class<Layout> layoutType,
            Class<State> stateType,
            Class<Source> sourceType,
            Class<Frames> framesType,
            WindowManager.LayoutParams attributes,
            Rect display,
            Rect bar,
            boolean visible)
            throws ReflectiveOperationException {
        // These are Android 15's framework types. The application itself uses public APIs.
        Layout layout = layoutType.getConstructor().newInstance();
        State state = stateType.getConstructor().newInstance();
        Source source =
                sourceType
                        .getConstructor(int.class, int.class)
                        .newInstance(0, WindowInsets.Type.navigationBars());
        Frames frames = framesType.getConstructor().newInstance();
        stateType.getMethod("setDisplayFrame", Rect.class).invoke(state, display);
        sourceType.getMethod("setFrame", Rect.class).invoke(source, bar);
        sourceType.getMethod("setVisible", boolean.class).invoke(source, visible);
        stateType.getMethod("addSource", sourceType).invoke(state, source);
        int fullscreen =
                Class.forName("android.app.WindowConfiguration")
                        .getField("WINDOWING_MODE_FULLSCREEN")
                        .getInt(null);
        layoutType
                .getMethod(
                        "computeFrames",
                        WindowManager.LayoutParams.class,
                        stateType,
                        Rect.class,
                        Rect.class,
                        int.class,
                        int.class,
                        int.class,
                        int.class,
                        float.class,
                        framesType)
                .invoke(
                        layout,
                        attributes,
                        state,
                        display,
                        display,
                        fullscreen,
                        display.width(),
                        200,
                        WindowInsets.Type.navigationBars(),
                        1f,
                        frames);
        Rect frame = (Rect) framesType.getField("frame").get(frames);
        return frame.bottom;
    }

    @Test
    public void missingMetricsDoesNotBreakRootInsetHandling() {
        MetricsWindowManager.metrics = null;
        dispatchRootInsets(navigation(48));
        layout();
        assertKeysAboveBottomBar(48);
    }

    @Test
    public void bottomEdgeOfSpaceKeyRemainsTouchableAfterFolding() {
        ime.hideWindow();
        foldTo(1200, 1600, 64);
        ime.showWindow(true);
        layout();
        tapBottomEdgeOfSpace(64);
    }

    @Test
    public void bottomRowClearsNavigationWhileTheWindowStillHasItsUnpaddedHeight() {
        ime.hideWindow();
        foldTo(800, 1200, 108);
        ime.showWindow(true);
        dispatchRootInsets(navigation(108));
        KeyboardView keys = input.findViewById(R.id.keyboard);
        int keyHeight = keys.getKeyboard().getHeight();

        // The phone reported correct inset padding while WindowManager still sized the
        // entire window to the unpadded key height. Legacy KeyboardView ignores the cap.
        layoutWithHeightSpec(View.MeasureSpec.makeMeasureSpec(keyHeight, View.MeasureSpec.EXACTLY));
        assertEquals(keyHeight, decor.getHeight());
        assertEquals(keyHeight, keys.getHeight());
        assertEquals(108, input.getPaddingBottom());
        assertKeysAboveBottomBar(108);
        tapBottomEdgeOfSpace(108);

        layout();
        assertEquals(keyHeight + 108, decor.getHeight());
        assertEquals(1f, input.getScaleY(), 0f);
        assertKeysAboveBottomBar(108);
    }

    private void tapBottomEdgeOfSpace(int barHeight) {
        KeyboardView keyboard = input.findViewById(R.id.keyboard);
        Keyboard.Key space =
                keyboard.getKeyboard().getKeys().stream()
                        .filter(key -> key.codes[0] == -10)
                        .findFirst()
                        .get();
        int[] position = new int[2];
        keyboard.getLocationOnScreen(position);
        float scale = input.getScaleY();
        assertTrue(
                "The bottom of the space key must be outside system navigation",
                position[1] + Math.round((space.y + space.height) * scale) <= height - barHeight);
        keyboard.getLocationInWindow(position);
        long time = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event =
                    MotionEvent.obtain(
                            time,
                            time,
                            action,
                            position[0] + space.x + space.width / 2f,
                            position[1] + (space.y + space.height - 1) * scale,
                            0);
            decor.dispatchTouchEvent(event);
            event.recycle();
        }
        assertEquals(" ", connection.getEditable().toString());
    }

    @Test
    public void parentProvidedSpaceIsNotAddedAgainByMetricsFallback() {
        foldTo(1200, 1600, 64);
        View parent = (View) input.getParent();
        parent.setPadding(0, 0, 0, 64);
        layout();
        assertEquals(0, input.getPaddingBottom());
        assertKeysAboveBottomBar(64);
        parent.setPadding(0, 0, 0, 0);
        layout();
        assertKeysAboveBottomBar(64);
    }

    @Test
    public void metricsFallbackTracksGestureAndSideNavigation() {
        foldTo(1200, 1600, 24);
        layout();
        assertKeysAboveBottomBar(24);
        for (boolean left : new boolean[] {false, true}) {
            Insets bar = Insets.of(left ? 32 : 0, 0, left ? 0 : 32, 0);
            WindowInsets side = new WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.navigationBars(), bar)
                    .setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(), bar)
                    .setVisible(WindowInsets.Type.navigationBars(), true).build();
            MetricsWindowManager.metrics = new WindowMetrics(new Rect(0, 0, width, height), side);
            dispatchRootInsets(navigation(0));
            layout();
            assertKeysAboveBottomBar(0);
            View keys = input.getChildAt(input.getChildCount() - 1);
            int[] position = new int[2];
            keys.getLocationOnScreen(position);
            assertEquals(left ? 32 : 0, position[0]);
            // A keyboard may be narrower than the available area; it must fit inside it.
            assertTrue(position[0] + keys.getWidth() <= width - (left ? 0 : 32));
        }
    }

    @Test
    public void unavailableMetricsWithEmptyRootCanRecoverOnNextLayout() {
        foldTo(1200, 1600, 64);
        MetricsWindowManager.metrics = null;
        layout();
        assertKeysAboveBottomBar(0);
        MetricsWindowManager.metrics = metrics(width, height, 64);
        layout();
        assertKeysAboveBottomBar(64);
    }

    @Test
    public void renderedImeNavigationProtectsKeysWhenBothInsetSourcesAreEmpty() throws Exception {
        foldTo(1200, 1600, 0);
        View frame = attachImeNavigationFrame(64);
        layout();
        assertKeysAboveBottomBar(64);
        frame.setVisibility(View.GONE);
        layout();
        assertKeysAboveBottomBar(0);
    }

    @Test
    public void samsungImeOwnedNavigationStaysInsideTheWindow() throws Exception {
        ReflectionHelpers.setStaticField(Build.class, "MANUFACTURER", "samsung");
        ime.hideWindow();
        foldTo(1200, 1600, 0);
        attachImeNavigationFrame(52);
        ime.showWindow(true);
        layout();

        WindowManager.LayoutParams attributes = ime.getWindow().getWindow().getAttributes();
        assertEquals(0, attributes.getFitInsetsSides() & WindowInsets.Side.BOTTOM);
        assertKeysAboveBottomBar(52);
    }

    private View attachImeNavigationFrame(int frameHeight) throws ReflectiveOperationException {
        Class<? extends View> frameClass =
                Class.forName("android.inputmethodservice.navigationbar.NavigationBarFrame")
                        .asSubclass(View.class);
        View frame =
                ReflectionHelpers.callConstructor(
                        frameClass, ReflectionHelpers.ClassParameter.from(Context.class, ime));
        ((ViewGroup) decor)
                .addView(
                        frame,
                        new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, frameHeight, Gravity.BOTTOM));
        return frame;
    }

    @Test
    public void samsungBottomKeysClearVisibleButtonsAfterFolding() {
        ReflectionHelpers.setStaticField(Build.class, "MANUFACTURER", "samsung");
        ime.hideWindow();
        foldTo(1200, 1600, 0);
        MetricsWindowManager.metrics = null;
        dispatchRootInsets(systemButtons(52));
        ime.showWindow(true);
        layout();
        assertKeysAboveBottomBar(52);
        tapBottomEdgeOfSpace(52);
        foldTo(800, 1200, 0);
        layout();
        assertKeysAboveBottomBar(0);
    }

    @Test
    public void metricsCanReportVisibleButtonsWhenTheImeInsetsDoNot() {
        foldTo(1200, 1600, 0);
        MetricsWindowManager.metrics = new WindowMetrics(new Rect(0, 0, width, height),
                systemButtons(52));
        layout();
        assertKeysAboveBottomBar(52);
        MetricsWindowManager.metrics = metrics(width, height, 0);
        layout();
        assertKeysAboveBottomBar(0);
    }

    @Test
    public void hiddenButtonsAndGestureOnlyAreaLeaveNoSamsungGap() {
        ReflectionHelpers.setStaticField(Build.class, "MANUFACTURER", "samsung");
        foldTo(1200, 1600, 0);
        dispatchRootInsets(systemButtons(52));
        layout();
        assertKeysAboveBottomBar(52);
        WindowInsets hidden = new WindowInsets.Builder(navigation(0))
                .setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(),
                        Insets.of(0, 0, 0, 52))
                .setInsetsIgnoringVisibility(WindowInsets.Type.tappableElement(),
                        Insets.of(0, 0, 0, 52))
                .setInsets(WindowInsets.Type.mandatorySystemGestures(), Insets.of(0, 0, 0, 24))
                .build();
        dispatchRootInsets(hidden);
        layout();
        assertKeysAboveBottomBar(0);
    }

    @Test
    @Config(sdk = 35)
    public void partialWidthNavigationBoundsProtectKeysWithoutAnEdgeInset() {
        foldTo(1200, 1600, 0);
        layout();
        int frameHeight = decor.getHeight();
        WindowInsets partialBar = new WindowInsets.Builder(navigation(0))
                .setFrame(width, frameHeight)
                .setBoundingRects(WindowInsets.Type.navigationBars(), Collections.singletonList(
                        new Rect(width / 4, frameHeight - 52, width / 2, frameHeight)))
                .setVisible(WindowInsets.Type.navigationBars(), true)
                .build();
        dispatchRootInsets(partialBar);
        layout();
        assertKeysAboveBottomBar(52);
        dispatchRootInsets(navigation(0));
        layout();
        assertKeysAboveBottomBar(0);
    }

    private static WindowInsets systemButtons(int bottom) {
        return new WindowInsets.Builder(navigation(0))
                .setInsets(WindowInsets.Type.tappableElement(), Insets.of(0, 0, 0, bottom))
                .setVisible(WindowInsets.Type.tappableElement(), true)
                .build();
    }

    private void foldTo(int newWidth, int newHeight, int navigationHeight) {
        View oldInput = input;
        width = newWidth;
        height = newHeight;
        ShadowDisplay displayState = Shadow.extract(
                ime.getWindow().getWindow().getWindowManager().getDefaultDisplay());
        displayState.setWidth(width);
        displayState.setHeight(height);
        MetricsWindowManager.metrics = metrics(width, height, navigationHeight);
        dispatchRootInsets(navigation(0));
        Configuration config = new Configuration(ime.getResources().getConfiguration());
        float density = ime.getResources().getDisplayMetrics().density;
        config.screenWidthDp = (int) (width / density);
        config.screenHeightDp = (int) (height / density);
        // Folding need not change orientation, but it does change the screen dimensions.
        config.orientation = Configuration.ORIENTATION_PORTRAIT;
        DisplayMetrics display = new DisplayMetrics();
        display.setTo(ime.getResources().getDisplayMetrics());
        display.widthPixels = width;
        display.heightPixels = height;
        ime.getResources().updateConfiguration(config, display);
        ime.onConfigurationChanged(config);
        input = (ViewGroup) ime.onCreateInputView();
        assertNotSame(oldInput, input);
        assertTrue("Configuration reset must attach the new keyboard", input.isAttachedToWindow());
    }

    private void dispatchRootInsets(WindowInsets insets) {
        ReflectionHelpers.setField(decor.getParent(), "mLastWindowInsets", insets);
        decor.dispatchApplyWindowInsets(insets);
    }

    private void layout() {
        layoutWithHeightSpec(View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST));
    }

    private void layoutWithHeightSpec(int heightSpec) {
        for (int pass = 0; pass < 3; pass++) {
            decor.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), heightSpec);
            decor.layout(0, 0, width, decor.getMeasuredHeight());
            // Position the wrap-content IME window at the screen bottom as WindowManager does.
            placeWindowAtBottom(decor, height - fittedBottomInset);
            decor.getViewTreeObserver().dispatchOnGlobalLayout();
        }
        assertFalse(
                "Drawing must resume once the keys are safely laid out",
                decor.getViewTreeObserver().dispatchOnPreDraw());
    }

    private static void placeWindowAtBottom(View window, int bottom) {
        ReflectionHelpers.setField(
                ReflectionHelpers.getField(window, "mAttachInfo"),
                "mWindowTop",
                bottom - window.getHeight());
    }

    private void assertKeysAboveBottomBar(int bottom) {
        View keys = input.getChildAt(input.getChildCount() - 1);
        int[] position = new int[2];
        keys.getLocationOnScreen(position);
        assertEquals(height - bottom, position[1] + Math.round(keys.getHeight() * input.getScaleY()));
    }

    private static WindowMetrics metrics(int width, int height, int bottom) {
        return new WindowMetrics(new Rect(0, 0, width, height), navigation(bottom));
    }

    private static WindowInsets navigation(int bottom) {
        return new WindowInsets.Builder()
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, bottom))
                .setInsetsIgnoringVisibility(
                        WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, bottom))
                .setVisible(WindowInsets.Type.navigationBars(), bottom > 0)
                .build();
    }

    @Implements(className = "android.view.WindowManagerImpl", isInAndroidSdk = false)
    public static class MetricsWindowManager extends ShadowWindowManagerImpl {
        static WindowMetrics metrics;

        @Implementation
        protected WindowMetrics getCurrentWindowMetrics() {
            if (metrics == null) throw new IllegalStateException("Metrics unavailable");
            return metrics;
        }
    }
}
