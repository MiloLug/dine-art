// SPDX-License-Identifier: MIT

package java.lang.invoke;

import dalvik.system.EmulatedStackFrame;
import dalvik.system.EmulatedStackFrame.StackFrameReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import sun.invoke.util.Wrapper;

/**
 * One lambda call site. Its lambda objects are instances of a {@link Proxy} class, and their
 * methods run method handles.
 *
 * <p>No static may lead to a class, handle or loader of the app: a dropped loader must be
 * collectable.
 */
final class LambdaProxy {
    private static final Object[] NO_ARGS = {};

    private final String name;
    private final String samName;
    /** The interfaces' methods, but Object's. The abstract ones named samName come first. */
    private final Entry[] entries;
    private final MethodType invokedType;
    private final MethodHandle implMethod;
    private final Constructor<?> constructor;

    static CallSite makeCallSite(MethodHandles.Lookup caller, String samName,
            MethodType invokedType, MethodHandle implMethod, Class<?>[] markers)
            throws LambdaConversionException {
        try {
            return new ConstantCallSite(
                    new LambdaProxy(caller, samName, invokedType, implMethod, markers).target());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new LambdaConversionException("no lambda for " + samName + invokedType, e);
        }
    }

    private LambdaProxy(MethodHandles.Lookup caller, String samName, MethodType invokedType,
            MethodHandle implMethod, Class<?>[] markers) throws ReflectiveOperationException {
        this.name = caller.lookupClass().getName() + "$$Lambda";
        this.samName = samName;
        this.invokedType = invokedType;
        this.implMethod = implMethod.asFixedArity();

        // Proxy refuses an interface that is listed twice.
        Set<Class<?>> interfaces = new LinkedHashSet<>();
        interfaces.add(invokedType.returnType());
        Collections.addAll(interfaces, markers);
        Class<?> proxyClass = Proxy.getProxyClass(caller.lookupClass().getClassLoader(),
                interfaces.toArray(new Class<?>[interfaces.size()]));
        constructor = proxyClass.getConstructor(InvocationHandler.class);
        constructor.setAccessible(true);

        Set<Class<?>> all = new LinkedHashSet<>();
        for (Class<?> i : interfaces) {
            addWithParents(i, all);
        }
        ArrayDeque<Entry> found = new ArrayDeque<>();
        for (Class<?> i : all) {
            for (Method method : i.getDeclaredMethodsUnchecked(false)) {
                if ((method.getModifiers() & (Modifier.STATIC | Modifier.PRIVATE)) != 0
                        || isObjectMethod(method)) {
                    continue;
                }
                if (isAbstract(method) && method.getName().equals(samName)) {
                    found.addFirst(new Entry(method));
                } else {
                    found.addLast(new Entry(method));
                }
            }
        }
        entries = found.toArray(new Entry[found.size()]);

        // An implementation that doesn't fit fails here, not at the first call.
        for (Entry entry : entries) {
            if (!isAbstract(entry.method) || !entry.method.getName().equals(samName)) {
                break;
            }
            entry.body = makeBody(entry.method);
        }
    }

    private static void addWithParents(Class<?> i, Set<Class<?>> all) {
        if (all.add(i)) {
            for (Class<?> parent : i.getInterfaces()) {
                addWithParents(parent, all);
            }
        }
    }

    /**
     * ART takes a target's own type for that of the call site and refuses a target after asType, so
     * the target is made with exactly invokedType.
     */
    private MethodHandle target() throws ReflectiveOperationException {
        if (invokedType.parameterCount() == 0) {
            return MethodHandles.constant(invokedType.returnType(), newLambda(NO_ARGS));
        }
        return new Factory(this);
    }

    private Object newLambda(Object[] captured) throws ReflectiveOperationException {
        return constructor.newInstance(new Handler(this, captured));
    }

    private static boolean isAbstract(Method method) {
        return Modifier.isAbstract(method.getModifiers());
    }

    /** An interface like Comparator declares methods of Object again. */
    private static boolean isObjectMethod(Method method) {
        switch (method.getName()) {
            case "equals":
                Class<?>[] parameters = method.getParameterTypes();
                return parameters.length == 1 && parameters[0] == Object.class;
            case "hashCode":
            case "toString":
                return method.getParameterTypes().length == 0;
            default:
                return false;
        }
    }

    /**
     * What a method runs, or null for one of Object's. By ArtMethod: the runtime passes a new Method
     * at each call, and comparing two of those is slow in the interpreter.
     */
    private Body body(Method method) throws IllegalAccessException {
        long artMethod = method.getArtMethod();
        for (Entry entry : entries) {
            if (entry.artMethod == artMethod) {
                Body body = entry.body;
                if (body == null) {
                    body = makeBody(entry.method);
                    entry.body = body;
                }
                return body;
            }
        }
        return null;
    }

    private Body makeBody(Method method) throws IllegalAccessException {
        Method declaration = mostDerived(method);
        if (!isAbstract(declaration)) {
            return new Body(defaultBody(declaration), false, method.getReturnType());
        }
        if (!method.getName().equals(samName)) {
            throw new AbstractMethodError(method.toString());
        }
        checkFits(method);
        return new Body(implMethod, true, method.getReturnType());
    }

    /**
     * The declaration of a method that no other overrides. Class.getMethods doesn't tell: it can list
     * an abstract method and leave out the default that overrides it.
     */
    private Method mostDerived(Method method) {
        List<Method> same = new ArrayList<>();
        for (Entry entry : entries) {
            Method other = entry.method;
            if (other.getName().equals(method.getName())
                    && other.getReturnType() == method.getReturnType()
                    && Arrays.equals(other.getParameterTypes(), method.getParameterTypes())) {
                same.add(other);
            }
        }
        Method result = null;
        for (Method candidate : same) {
            if (!isOverridden(candidate, same) && (result == null || isAbstract(result))) {
                result = candidate;
            }
        }
        return result;
    }

    private static boolean isOverridden(Method method, List<Method> same) {
        for (Method other : same) {
            if (other != method
                    && method.getDeclaringClass().isAssignableFrom(other.getDeclaringClass())) {
                return true;
            }
        }
        return false;
    }

    private void checkFits(Method method) {
        // Both types are made anew: one that the runtime made has no form, which isConvertibleTo
        // and the methods that derive a type need.
        Class<?>[] captured = invokedType.ptypes();
        Class<?>[] parameters = method.getParameterTypes();
        Class<?>[] all = Arrays.copyOf(captured, captured.length + parameters.length);
        System.arraycopy(parameters, 0, all, captured.length, parameters.length);
        MethodType wanted = MethodType.methodType(method.getReturnType(), all);
        MethodType type = MethodType.methodType(
                implMethod.type().rtype(), implMethod.type().ptypes());
        if (!type.isConvertibleTo(wanted)) {
            throw new WrongMethodTypeException("cannot convert " + type + " to " + wanted);
        }
    }

    private static MethodHandle defaultBody(Method method) throws IllegalAccessException {
        // Lifts the check that the lookup's class is the special caller.
        method.setAccessible(true);
        return MethodHandles.Lookup.IMPL_LOOKUP
                .unreflectSpecial(method, method.getDeclaringClass()).asFixedArity();
    }

    /** The class of a boxed value of the type, or the type itself. */
    private static Class<?> wrapped(Class<?> type) {
        return type.isPrimitive() ? Wrapper.forPrimitiveType(type).wrapperType() : type;
    }

    /**
     * The conversions of LambdaMetafactory. Not with asType: a constructor's handle breaks after
     * one, ART boxes to no interface, and unboxes a wrong class with another exception.
     */
    private static Object convert(Object value, Class<?> to, Class<?> wrapped) {
        if (value != null && value.getClass() == wrapped) {
            return value;
        }
        if (!to.isPrimitive()) {
            return to.cast(value);
        }
        if (to == void.class) {
            return null;
        }
        if (value == null) {
            throw new NullPointerException("null for a value of type " + to);
        }
        Class<?> from = value.getClass();
        Wrapper wrapper = Wrapper.forPrimitiveType(to);
        if (!Wrapper.isWrapperType(from)
                || !wrapper.isConvertibleFrom(Wrapper.forWrapperType(from))) {
            throw new ClassCastException(from.getName() + " cannot be cast to " + to);
        }
        return wrapper.wrap(value);
    }

    private static final class Entry {
        final Method method;
        final long artMethod;
        volatile Body body;

        Entry(Method method) {
            this.method = method;
            artMethod = method.getArtMethod();
        }
    }

    /** What an interface method runs. */
    private static final class Body {
        final boolean isImplementation;
        private final MethodHandle handle;
        private final Class<?>[] parameterTypes;
        private final Class<?>[] wrappedTypes;
        private final Class<?> returnType;
        private final Class<?> wrappedReturnType;
        /** For more arguments than call passes by itself, else null. */
        private final MethodHandle spreader;

        Body(MethodHandle handle, boolean isImplementation, Class<?> returnType) {
            this.handle = handle;
            this.isImplementation = isImplementation;
            this.returnType = returnType;
            wrappedReturnType = wrapped(returnType);
            parameterTypes = handle.type().ptypes();
            wrappedTypes = new Class<?>[parameterTypes.length];
            for (int i = 0; i < wrappedTypes.length; i++) {
                wrappedTypes[i] = wrapped(parameterTypes[i]);
            }
            // Not asSpreader: it needs the form of the handle's type.
            spreader = parameterTypes.length <= 8 ? null : new Transformers.Spreader(handle,
                    MethodType.methodType(handle.type().rtype(), Object[].class),
                    parameterTypes.length);
        }

        /** The values in first have the types of the handle. May change rest. */
        Object run(Object[] first, Object[] rest) throws Throwable {
            Object[] all = rest;
            if (first.length != 0) {
                all = new Object[first.length + rest.length];
                System.arraycopy(first, 0, all, 0, first.length);
                System.arraycopy(rest, 0, all, first.length, rest.length);
            }
            for (int i = first.length; i < all.length; i++) {
                all[i] = convert(all[i], parameterTypes[i], wrappedTypes[i]);
            }
            return convert(call(all), returnType, wrappedReturnType);
        }

        // ART passes a few arguments by itself; a Spreader builds two frames in Java.
        private Object call(Object[] all) throws Throwable {
            switch (all.length) {
                case 0:
                    return handle.invoke();
                case 1:
                    return handle.invoke(all[0]);
                case 2:
                    return handle.invoke(all[0], all[1]);
                case 3:
                    return handle.invoke(all[0], all[1], all[2]);
                case 4:
                    return handle.invoke(all[0], all[1], all[2], all[3]);
                case 5:
                    return handle.invoke(all[0], all[1], all[2], all[3], all[4]);
                case 6:
                    return handle.invoke(all[0], all[1], all[2], all[3], all[4], all[5]);
                case 7:
                    return handle.invoke(all[0], all[1], all[2], all[3], all[4], all[5], all[6]);
                case 8:
                    return handle.invoke(all[0], all[1], all[2], all[3],
                            all[4], all[5], all[6], all[7]);
                default:
                    return spreader.invoke(all);
            }
        }
    }

    /** The target of a call site that captures values: takes them and makes a lambda object. */
    private static final class Factory extends Transformers.Transformer {
        private final LambdaProxy site;

        Factory(LambdaProxy site) {
            super(site.invokedType);
            this.site = site;
        }

        @Override
        public void transform(EmulatedStackFrame frame) throws Throwable {
            StackFrameReader reader = new StackFrameReader();
            reader.attach(frame);
            Object[] captured = new Object[type().parameterCount()];
            for (int i = 0; i < captured.length; i++) {
                captured[i] = next(reader, type().parameterType(i));
            }
            frame.setReturnValueTo(site.newLambda(captured));
        }

        private static Object next(StackFrameReader reader, Class<?> type) {
            if (type == int.class) return reader.nextInt();
            if (type == long.class) return reader.nextLong();
            if (type == boolean.class) return reader.nextBoolean();
            if (type == double.class) return reader.nextDouble();
            if (type == float.class) return reader.nextFloat();
            if (type == char.class) return reader.nextChar();
            if (type == byte.class) return reader.nextByte();
            if (type == short.class) return reader.nextShort();
            return reader.nextReference(type);
        }
    }

    private static final class Handler implements InvocationHandler {
        private final LambdaProxy site;
        private final Object[] captured;

        Handler(LambdaProxy site, Object[] captured) {
            this.site = site;
            this.captured = captured;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (args == null) {
                args = NO_ARGS;
            }
            Body body = site.body(method);
            if (body != null) {
                return body.run(body.isImplementation ? captured : new Object[] {proxy}, args);
            }
            switch (method.getName()) {
                case "equals":
                    return proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                default:
                    return site.name + "@" + Integer.toHexString(System.identityHashCode(proxy));
            }
        }
    }
}
