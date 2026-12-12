package _dev.test;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;

/**
 * Calls the package-private code of the plugin: tests live in '_dev', which is not packaged, so they can't be in
 * the plugin package.
 */
final class Internals {

    static final String PACKAGE = "dev.jeka.plugins.android.";

    private Internals() {
    }

    static Object newInstance(String simpleClassName) throws Exception {
        Constructor<?> constructor = Class.forName(PACKAGE + simpleClassName).getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    static Object invokeStatic(String simpleClassName, String methodName, Object... args) throws Exception {
        return invoke(Class.forName(PACKAGE + simpleClassName), null, methodName, args);
    }

    static Object invoke(Object target, String methodName, Object... args) throws Exception {
        return invoke(target.getClass(), target, methodName, args);
    }

    private static Object invoke(Class<?> clazz, Object target, String methodName, Object... args) throws Exception {
        Method method = Arrays.stream(clazz.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(methodName))
                .filter(candidate -> candidate.getParameterCount() == args.length)
                .findFirst()
                .orElseThrow(() -> new NoSuchMethodException(clazz.getName() + "." + methodName));
        method.setAccessible(true);
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        }
    }

}
