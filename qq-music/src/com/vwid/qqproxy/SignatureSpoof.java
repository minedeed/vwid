package com.vwid.qqproxy;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Parcel;
import android.os.Parcelable;
import android.util.Base64;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.security.MessageDigest;
import java.util.Map;

/**
 * Restores the original Tencent APK certificate in PackageInfo responses
 * for the patched QQ Music public build (com.tencent.qqmusiccar.pub),
 * so any runtime signature check / OAuth sees the stock certificate.
 */
public final class SignatureSpoof {
    private static final String TAG = "QQSig";
    private static final String TARGET_PKG = "com.tencent.qqmusiccar.pub";
    private static final String STOCK_PKG = "com.tencent.qqmusiccar";

    // Exact X.509 DER certificate from orig-qqmusiccar.apk META-INF/ANDROIDR.RSA
    // Subject: CN=Tencent, OU=Tencent, O=Tencent, L=Beijing, ST=Beijing, C=86
    // MD5 : cb:d27c:d7c8:6122:7d01:3a25:b2d1:0f07:99  (see below)
    // SHA1: e8:9f:0e:46:9c:30:6b:8c:3d:4c:e3:8b:44:58:1f:23:6f:9e:00:9d (computed at runtime)
    private static final String ORIG_CERT_B64 =
            "MIICRzCCAbCgAwIBAgIETMVEnTANBgkqhkiG9w0BAQUFADBnMQswCQYDVQQGEwI4NjEQMA4GA1UE" +
            "CBMHQmVpamluZzEQMA4GA1UEBxMHQmVpamluZzEQMA4GA1UEChMHVGVuY2VudDEQMA4GA1UECxMH" +
            "VGVuY2VudDEQMA4GA1UEAxMHVGVuY2VudDAgFw0xMDEwMjUwODQ5MzNaGA8yMDYwMTAxMjA4NDkz" +
            "M1owZzELMAkGA1UEBhMCODYxEDAOBgNVBAgTB0JlaWppbmcxEDAOBgNVBAcTB0JlaWppbmcxEDAO" +
            "BgNVBAoTB1RlbmNlbnQxEDAOBgNVBAsTB1RlbmNlbnQxEDAOBgNVBAMTB1RlbmNlbnQwgZ8wDQYJ" +
            "KoZIhvcNAQEBBQADgY0AMIGJAoGBAIuaW7d2DRSI3MR8HZraLks/CY05YLMT91N3Dql7kFKJikPH" +
            "ICE3MgH4STXpr/Y/TFVTTe1iAlimWcplCgNvg8j80Tk744bRDKcUTcIEREf5KvNcxAb3njFv27as" +
            "Nxm+UTP6a03z9lShAAmZ3wlDbTwUS32sKqT9D0wyrywFFrQfAgMBAAEwDQYJKoZIhvcNAQEFBQAD" +
            "gYEAUFo89Ir/3j572S+5aWNHq65nQAjeNLc0zgTRWqsyD3QcFd4mTzZkRlb7hS0Ap0f1qw+wsCZs" +
            "m5zf47gyxgFCFT6/rt8CtB424pVuBw92JR+8ZdDxLfiN9iZvGU6x11uJMhGUZS3yO2y6GH7cDZzd" +
            "ex73hKk8p3HcXjuHFCSVO6k=";

    private static volatile boolean sInstalled = false;
    private static Signature sOrigSig;

    private SignatureSpoof() {}

    public static void install(Context base) {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        try {
            byte[] der = Base64.decode(ORIG_CERT_B64, Base64.DEFAULT);
            sOrigSig = new Signature(der);

            boolean creatorOk = hookPackageInfoCreator();
            boolean pmOk = hookIPackageManager(base);
            Log.i(TAG, "installed: creatorHook=" + creatorOk + " ipmHook=" + pmOk);

            if (base != null) {
                verifySelf(base);
            }
        } catch (Throwable t) {
            Log.e(TAG, "install failed", t);
        }
    }

    private static boolean hookPackageInfoCreator() {
        try {
            Field creatorField = PackageInfo.class.getDeclaredField("CREATOR");
            makeMutable(creatorField);
            @SuppressWarnings("unchecked")
            final Parcelable.Creator<PackageInfo> origCreator =
                    (Parcelable.Creator<PackageInfo>) creatorField.get(null);

            Parcelable.Creator<PackageInfo> wrapper = new Parcelable.Creator<PackageInfo>() {
                @Override
                public PackageInfo createFromParcel(Parcel source) {
                    PackageInfo pi = origCreator.createFromParcel(source);
                    patchPackageInfo(pi);
                    return pi;
                }

                @Override
                public PackageInfo[] newArray(int size) {
                    return origCreator.newArray(size);
                }
            };
            creatorField.set(null, wrapper);

            try {
                Field mCreators = Parcel.class.getDeclaredField("mCreators");
                mCreators.setAccessible(true);
                Object map = mCreators.get(null);
                if (map instanceof Map) {
                    ((Map<?, ?>) map).clear();
                }
            } catch (Throwable ignored) {}
            try {
                Field sPaired = Parcel.class.getDeclaredField("sPairedCreators");
                sPaired.setAccessible(true);
                Object map = sPaired.get(null);
                if (map instanceof Map) {
                    ((Map<?, ?>) map).clear();
                }
            } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "hookPackageInfoCreator failed: " + t);
            return false;
        }
    }

    private static boolean hookIPackageManager(Context base) {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method currentAT = atClass.getDeclaredMethod("currentActivityThread");
            currentAT.setAccessible(true);
            Object at = currentAT.invoke(null);

            Field sPmField = atClass.getDeclaredField("sPackageManager");
            sPmField.setAccessible(true);
            final Object origPm = sPmField.get(at);
            if (origPm == null) {
                return false;
            }

            Class<?> ipmClass = Class.forName("android.content.pm.IPackageManager");
            Object proxyPm = Proxy.newProxyInstance(
                    ipmClass.getClassLoader(),
                    new Class<?>[]{ipmClass},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                            Object res = method.invoke(origPm, args);
                            if (res instanceof PackageInfo && "getPackageInfo".equals(method.getName())) {
                                patchPackageInfo((PackageInfo) res);
                            }
                            return res;
                        }
                    });

            sPmField.set(at, proxyPm);

            if (base != null) {
                PackageManager pm = base.getPackageManager();
                if (pm != null) {
                    Field mPmField = pm.getClass().getDeclaredField("mPM");
                    makeMutable(mPmField);
                    mPmField.set(pm, proxyPm);
                }
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "hookIPackageManager failed: " + t);
            return false;
        }
    }

    private static void patchPackageInfo(PackageInfo pi) {
        if (pi == null || sOrigSig == null) {
            return;
        }
        if (!TARGET_PKG.equals(pi.packageName) && !STOCK_PKG.equals(pi.packageName)) {
            return;
        }
        if (pi.signatures != null && pi.signatures.length > 0) {
            pi.signatures = new Signature[]{sOrigSig};
        }
        if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            try {
                Field detailsField = pi.signingInfo.getClass().getDeclaredField("mSigningDetails");
                detailsField.setAccessible(true);
                Object details = detailsField.get(pi.signingInfo);
                if (details != null) {
                    Field sigsField = details.getClass().getDeclaredField("signatures");
                    makeMutable(sigsField);
                    sigsField.set(details, new Signature[]{sOrigSig});
                    try {
                        Field pastField = details.getClass().getDeclaredField("pastSigningCertificates");
                        makeMutable(pastField);
                        Object curPast = pastField.get(details);
                        if (curPast != null) {
                            pastField.set(details, new Signature[]{sOrigSig});
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable t) {
                Log.w(TAG, "patchSigningInfo warning: " + t.getMessage());
            }
        }
    }

    private static void makeMutable(Field f) {
        f.setAccessible(true);
        try {
            Field af = Field.class.getDeclaredField("accessFlags");
            af.setAccessible(true);
            af.setInt(f, f.getModifiers() & ~Modifier.FINAL);
        } catch (Throwable ignored) {}
        try {
            Field mod = Field.class.getDeclaredField("modifiers");
            mod.setAccessible(true);
            mod.setInt(f, f.getModifiers() & ~Modifier.FINAL);
        } catch (Throwable ignored) {}
    }

    private static void verifySelf(Context ctx) {
        try {
            @SuppressWarnings("deprecation")
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES);
            if (pi != null && pi.signatures != null && pi.signatures.length > 0) {
                byte[] b = pi.signatures[0].toByteArray();
                Log.i(TAG, "selfCheck pkg=" + pi.packageName
                        + " MD5=" + digest("MD5", b)
                        + " SHA1=" + digest("SHA-1", b)
                        + " SHA256=" + digest("SHA-256", b));
            }
        } catch (Throwable t) {
            Log.w(TAG, "selfCheck warning: " + t.getMessage());
        }
    }

    private static String digest(String alg, byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance(alg);
        byte[] d = md.digest(data);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte x : d) {
            sb.append(String.format("%02x", x & 0xff));
        }
        return sb.toString();
    }
}
