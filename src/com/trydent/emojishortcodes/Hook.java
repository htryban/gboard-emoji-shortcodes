package com.trydent.emojishortcodes;

import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.util.Log;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.TextAttribute;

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
    /** InputConnection methods already hooked (per implementing class). */
    private static final Set<Method> hookedIc = new HashSet<>();
    /** The Enter key-down was swallowed, so swallow its key-up too. */
    private static volatile boolean swallowEnterUp;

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

    /**
     * Hook the class of the keyboard's InputConnection (normally the framework's
     * RemoteInputConnection, in this process only) to catch Enter however Gboard sends it.
     */
    static void hookInputConnection(InputConnection ic) {
        Hook h = instance;
        if (ic == null || h == null) return;
        Class<?> c = ic.getClass();
        h.hookIc(c, "commitText", CharSequence.class, int.class);
        if (Build.VERSION.SDK_INT >= 33) {
            h.hookIc(c, "commitText", CharSequence.class, int.class, TextAttribute.class);
        }
        h.hookIc(c, "sendKeyEvent", KeyEvent.class);
        h.hookIc(c, "performEditorAction", int.class);
    }

    private void hookIc(Class<?> c, final String name, Class<?>... params) {
        Method m;
        try {
            m = c.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            return;
        }
        // A default interface method just forwards to one hooked here.
        if (m.getDeclaringClass().isInterface()) return;
        synchronized (hookedIc) {
            if (!hookedIc.add(m)) return;
        }
        hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
            try {
                if (isEnter(name, chain)) return true;
            } catch (Throwable t) {
                log("enter " + name, t);
            }
            return chain.proceed();
        });
        log("hooked " + m.getDeclaringClass().getName() + "." + name + "/" + params.length);
    }

    /** True if this call is an Enter that a showing strip took over. */
    private static boolean isEnter(String name, XposedInterface.Chain c) {
        switch (name) {
            case "commitText":
                Object text = c.getArg(0);
                return text instanceof CharSequence && "\n".contentEquals((CharSequence) text)
                        && enterToStrip("newline");
            case "performEditorAction":
                return enterToStrip("action " + c.getArg(0));
            case "sendKeyEvent":
                KeyEvent ev = (KeyEvent) c.getArg(0);
                int code = ev == null ? 0 : ev.getKeyCode();
                if (code != KeyEvent.KEYCODE_ENTER && code != KeyEvent.KEYCODE_NUMPAD_ENTER) return false;
                if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                    if (ev.getRepeatCount() > 0) return swallowEnterUp;
                    boolean took = enterToStrip("key");
                    swallowEnterUp = took;
                    return took;
                }
                if (ev.getAction() == KeyEvent.ACTION_UP && swallowEnterUp) {
                    swallowEnterUp = false;
                    return true;
                }
                return false;
            default:
                return false;
        }
    }

    private static boolean enterToStrip(String via) {
        Controller[] all;
        synchronized (controllers) {
            all = controllers.values().toArray(new Controller[0]);
        }
        for (Controller ctl : all) if (ctl.onEnter(via)) return true;
        return false;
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
