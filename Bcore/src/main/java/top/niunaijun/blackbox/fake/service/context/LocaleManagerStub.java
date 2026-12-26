package top.niunaijun.blackbox.fake.service.context;

import android.content.Context;
import android.os.LocaleList;
import java.lang.reflect.Method;
import black.android.app.BRILocaleManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;

/**
 * Chrome calls LocaleManager.getApplicationLocales(guestPkg); system checks
 * READ_APP_SPECIFIC_LOCALES against host uid and throws SecurityException,
 * crashing Chrome main. Guest has no app-specific locales: return empty list
 * (system default), same semantics as an unmanaged fresh install.
 */
public class LocaleManagerStub extends BinderInvocationStub {

    public LocaleManagerStub() {
        super(BRServiceManager.get().getService(Context.LOCALE_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRILocaleManagerStub.get().asInterface(
                BRServiceManager.get().getService(Context.LOCALE_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.LOCALE_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getApplicationLocales")
    public static class GetApplicationLocales extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return LocaleList.getEmptyLocaleList();
        }
    }
}
