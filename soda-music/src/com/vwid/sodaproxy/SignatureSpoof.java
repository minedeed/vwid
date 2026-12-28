package com.vwid.sodaproxy;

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
 * Restores the original ByteDance APK certificate in PackageInfo responses
 * for com.luna.music.car so Douyin OAuth / Passport login and SDK signature
 * checks succeed identically to the stock APK.
 */
public final class SignatureSpoof {
    private static final String TAG = "SodaSig";
    private static final String TARGET_PKG = "com.luna.music.car";

    // Exact X.509 DER certificate from orig-soda.apk META-INF/CERT.RSA
    // MD5 : cf9024ea72d9c71813238b13ea107a3d
    // SHA1: 26d0b419505f9e747bac03d6be8e691de3d8e188
    private static final String ORIG_CERT_B64 =
            "MIIDczCCAlugAwIBAgIEThmbojANBgkqhkiG9w0BAQsFADBpMQswCQYDVQQGEwJjbjEQMA4GA1UE" +
            "CBMHYmVpamluZzEQMA4GA1UEBxMHYmVpamluZzESMBAGA1UEChMJYnl0ZWRhbmNlMRAwDgYDVQQL" +
            "EwdVbmtub3duMRAwDgYDVQQDEwdVbmtub3duMCAXDTI1MDYyNDEyMjYxMloYDzIwNTIxMTA5MTIy" +
            "NjEyWjBpMQswCQYDVQQGEwJjbjEQMA4GA1UECBMHYmVpamluZzEQMA4GA1UEBxMHYmVpamluZzES" +
            "MBAGA1UEChMJYnl0ZWRhbmNlMRAwDgYDVQQLEwdVbmtub3duMRAwDgYDVQQDEwdVbmtub3duMIIB" +
            "IjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAysG7Gzf5hEkB3gVvfMYLMIEkYWviJqzuxo4P" +
            "WnWgvH2FEZ3PwaEqQ++vuRjggiexuu++HSd19FUUba8er+4SpUrnxwEjwndyMM17hpjYBsUSuuh/" +
            "m3pBg77i3XmBgQnkeV+IzJLW7yuaefwk1i+bYrBMZwZqQV4BcCcEi9ukpFGsPXuwsgEiABWs2Lcf" +
            "x/kC0J1HgLuBh9sXCOmN0l6aeAEy3ieSLVphpq3J9/McKm+Df9u56k3oGzECpz3XEq/+9sEAqiSg" +
            "a3mjXBdFHIwtV/c32kH9qu2bVjbPMTDYpLSJX/HTXK25jBcU+eh2LMJeJua8aKGdaZNHf+FqkKJe" +
            "XQIDAQABoyEwHzAdBgNVHQ4EFgQU2iIPqiCZ8jzISNZSsXBnTg8RDTUwDQYJKoZIhvcNAQELBQAD" +
            "ggEBAJdJxZ5So4xv/fZ/i49dy7beyBjbVzE2hwejbFbTAmTHXbAKsqHdcGcNWEcbAt6hjBY7GjhC" +
            "+gBDGxCMVCj7ahwpofo+KzwzmY9paazVKw6icIJV2eh7vctFzxApMpvRCtIhMuQSFnjOjY3NrThk" +
            "lEOp/nmlS19ZFAwLPQ1DIvCs4hyXsdGa+Tt12q7kSSwzt22BnJaNs0gWs7vS7FHAmWFnxsxwbG4l" +
            "dVgl1wG2jmaIGwCp6RHc2GR7xnvP9sNYW3iBDruud2C8HT66BdSTufOwaZyZQ3CebhkUJgvxmysW" +
            "tUUieJ3T+edKSgZs0yyxxaOINcT9TqpGQoSxRtcSvko=";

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

            // Clear Parcel's cached creators map so readParcelable uses our wrapper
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
        if (!TARGET_PKG.equals(pi.packageName)) {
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
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(TARGET_PKG, PackageManager.GET_SIGNATURES);
            if (pi != null && pi.signatures != null && pi.signatures.length > 0) {
                byte[] b = pi.signatures[0].toByteArray();
                Log.i(TAG, "selfCheck MD5=" + digest("MD5", b) + " SHA1=" + digest("SHA-1", b));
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
