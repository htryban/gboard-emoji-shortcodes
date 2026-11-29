package com.trydent.emojishortcodes;

import android.inputmethodservice.InputMethodService;
import android.util.Log;
import android.view.inputmethod.EditorInfo;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * LSPosed entry point (modern libxposed API 102). Hooks only public InputMethodService
 * callbacks on Gboard's service class (com.android.inputmethod.latin.LatinIME, declared in
 * its manifest), so nothing depends on Gboard's obfuscated internals. Gboard forks that keep
 * that class under another package name (e.g. Morphe-patched builds) work the same way.
 */
public class Hook extends XposedModule {
    static final String TAG = "EmojiShortcodes";
    static final String GBOARD = "com.google.android.inputmethod.latin";
    /** Packages in the default scope; any other scoped package with LatinIME also works. */
    static final Set<String> KNOWN = new HashSet<>(Arrays.asList(
            GBOARD,
            "app.morphe.android.inputmethod.latin"));  // Gboard Rambler (Morphe-patched)
    static final String IME_CLASS = "com.android.inputmethod.latin.LatinIME";

    static volatile Hook instance;
    static String modulePath;
    private static final Map<InputMethodService, Controller> controllers = new WeakHashMap<>();

    private String processName;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        instance = this;
        processName = param.getProcessName();
        modulePath = getModuleApplicationInfo().sourceDir;
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        String pkg = param.getPackageName();
        // Only the keyboard's main process (named after the package) runs the IME service.
        if (!param.isFirstPackage() || !pkg.equals(processName)) return;
        Class<?> ime;
        try {
            ime = Class.forName(IME_CLASS, false, param.getClassLoader());
        } catch (ClassNotFoundException e) {
            if (KNOWN.contains(pkg)) log("LatinIME not found in " + pkg + "; service class changed?");
            return;
        }

        hook(ime, "onUpdateSelection", new H() {
            @Override void after(XposedInterface.Chain c) {
                ctl(c).onSelectionChanged((Integer) c.getArg(2), (Integer) c.getArg(3));
            }
        }, int.class, int.class, int.class, int.class, int.class, int.class);

        hook(ime, "onComputeInsets", new H() {
            @Override void after(XposedInterface.Chain c) {
                ctl(c).onInsets((InputMethodService.Insets) c.getArg(0));
            }
        }, InputMethodService.Insets.class);

        hook(ime, "onStartInputView", new H() {
            @Override void after(XposedInterface.Chain c) {
                ctl(c).onStartInputView();
            }
        }, EditorInfo.class, boolean.class);

        H hide = new H() {
            @Override void before(XposedInterface.Chain c) {
                ctl(c).hide();
            }
        };
        hook(ime, "onFinishInputView", hide, boolean.class);
        hook(ime, "onWindowHidden", hide);
        hook(ime, "onDestroy", hide);
        log("hooked " + pkg + "/" + IME_CLASS + " via " + getFrameworkName() + " " + getFrameworkVersion()
                + " (API " + getApiVersion() + ")");
    }

    private static Controller ctl(XposedInterface.Chain c) {
        InputMethodService ims = (InputMethodService) c.getThisObject();
        synchronized (controllers) {
            Controller ctl = controllers.get(ims);
            if (ctl == null) {
                ctl = new Controller(ims);
                controllers.put(ims, ctl);
            }
            return ctl;
        }
    }

    /** Hook the most-derived declaration of a method so overrides that skip super are still caught. */
    private void hook(Class<?> cls, String name, final H cb, Class<?>... params) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            Method m;
            try {
                m = c.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException ignored) {
                continue;
            }
            hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                try { cb.before(chain); } catch (Throwable t) { log("before " + name, t); }
                Object result = chain.proceed();
                try { cb.after(chain); } catch (Throwable t) { log("after " + name, t); }
                return result;
            });
            return;
        }
        log("method not found: " + name);
    }

    static void log(String s) {
        Hook h = instance;
        if (h != null) h.log(Log.INFO, TAG, s);
        else Log.i(TAG, s);
    }

    static void log(String s, Throwable t) {
        Hook h = instance;
        if (h != null) h.log(Log.WARN, TAG, s, t);
        else Log.w(TAG, s, t);
    }

    /** Before/after callbacks; failures are logged and never break the keyboard. */
    abstract static class H {
        void before(XposedInterface.Chain c) throws Throwable {}
        void after(XposedInterface.Chain c) throws Throwable {}
    }
}
