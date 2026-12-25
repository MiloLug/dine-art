// SPDX-License-Identifier: MIT
import dalvik.system.PathClassLoader;
import java.io.IOException;
import java.io.Serializable;
import java.lang.invoke.LambdaConversionException;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BiFunction;
import java.util.function.BinaryOperator;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Function;
import java.util.function.IntBinaryOperator;
import java.util.function.IntFunction;
import java.util.function.IntToLongFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;

public class Main {
    private final String name;

    Main(String name) {
        this.name = name;
    }

    private String privateMethod(String s) {
        return name + s;
    }

    @Override
    public String toString() {
        return "Main " + name;
    }

    static class Sub extends Main {
        Sub() {
            super("sub");
        }

        @Override
        public String toString() {
            Supplier<String> s = super::toString;
            return "Sub of " + s.get();
        }
    }

    static long wide(long l) {
        return l + (1L << 40);
    }

    static String object(Object o) {
        return o.getClass().getSimpleName() + ' ' + o;
    }

    interface Shorts { short get(short s); }
    interface Bytes { byte get(byte b); }
    interface Chars { char get(char c); }
    interface Floats { float get(float f); }
    interface ToComparable { Comparable<?> get(int i); }
    interface Many { String get(int a, long b, double c, String d, boolean e, byte f); }

    static <T extends Comparable<T>> String comparable(T t) {
        return object(t);
    }

    static String many(int a, long b, double c, String d, boolean e, byte f) {
        return a + " " + b + " " + c + " " + d + " " + e + " " + f;
    }

    static void implementations() {
        System.out.println("-- implementations");
        Main main = new Main("bound");
        ToIntFunction<String> unbound = String::length;
        Function<String, String> bound = "receiver "::concat;
        Function<String, Main> constructor = Main::new;
        Function<char[], String> stringConstructor = String::new;
        Supplier<List<String>> noArgs = ArrayList::new;
        IntFunction<int[]> array = int[]::new;
        ToIntFunction<List<?>> interfaceMethod = List::size;
        Function<String, String> privateMethod = main::privateMethod;
        Function<Object[], List<Object>> varargsArray = Arrays::asList;
        BiFunction<String, Object, String> varargs = String::format;
        System.out.println(unbound.applyAsInt("four"));
        System.out.println(bound.apply("s"));
        System.out.println(constructor.apply("made"));
        System.out.println(stringConstructor.apply(new char[] {'o', 'k'}));
        System.out.println(noArgs.get() + " " + (noArgs.get() != noArgs.get()));
        System.out.println(array.apply(3).length);
        System.out.println(interfaceMethod.applyAsInt(Arrays.asList(1, 2)));
        System.out.println(privateMethod.apply(" private"));
        System.out.println(varargsArray.apply(new Object[] {1, "two"}));
        System.out.println(varargs.apply("<%s>", 5));
        System.out.println(new Sub());
        try {
            String none = null;
            Supplier<String> s = none::trim;
            System.out.println("no exception for a null receiver");
        } catch (NullPointerException expected) {
            System.out.println("null receiver: NullPointerException");
        }
    }

    static void captures() {
        System.out.println("-- captures");
        for (int i = 0; i < 2; i++) {
            boolean z = i == 0;
            byte b = (byte) (-1 - i);
            char c = (char) ('a' + i);
            short s = (short) (-300 - i);
            int n = 70000 + i;
            long l = (5L << 32) + i;
            float f = 1.5f + i;
            double d = 2.25 + i;
            String str = "s" + i;
            Object none = null;
            Function<String, String> all = arg ->
                    z + " " + b + " " + l + " " + c + " " + s + " " + str + " " + n + " " + d + " " + f + " " + none + arg;
            System.out.println(all.apply("!"));
        }
        int two = 2;
        String three = "three";
        BiFunction<Long, String, String> fourValues = (one, four) -> two + " " + three + " " + one + " " + four;
        System.out.println(fourValues.apply(1L, "four"));
        long five = 5;
        char six = '6';
        double seven = 7;
        Object eight = "eight";
        BiFunction<Long, String, String> fiveValues = (one, four) ->
                two + " " + three + " " + five + " " + one + " " + four;
        BiFunction<Long, String, String> sevenValues = (one, four) ->
                two + " " + three + " " + five + " " + six + " " + seven + " " + one + " " + four;
        BiFunction<Long, String, String> eightValues = (one, four) ->
                two + " " + three + " " + five + " " + six + " " + seven + " " + eight + " " + one + " " + four;
        System.out.println(fiveValues.apply(1L, "four"));
        System.out.println(sevenValues.apply(1L, "four"));
        System.out.println(eightValues.apply(1L, "four"));
        // One call site, a value of its own in each object.
        List<Supplier<Integer>> suppliers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            int n = i;
            suppliers.add(() -> n * n);
        }
        int sum = 0;
        for (Supplier<Integer> s : suppliers) {
            sum = sum * 10 + s.get();
        }
        System.out.println(sum);
    }

    static void conversions() {
        System.out.println("-- conversions");
        Function<Integer, Integer> unboxAndBox = Math::abs;
        ToLongFunction<Integer> unboxAndWiden = Main::wide;
        IntToLongFunction widen = Main::wide;
        ToLongFunction<Integer> widenResult = Integer::intValue;
        ToDoubleFunction<Integer> widenBoxedResult = Integer::valueOf;
        IntFunction<String> boxArgument = Main::object;
        IntFunction<Number> boxResult = i -> i + 1;
        Consumer<List<String>> dropResult = List::clear;
        List<String> list = new ArrayList<>();
        Consumer<String> dropBoolean = list::add;
        BinaryOperator<Integer> generic = Integer::sum;
        IntBinaryOperator primitive = Integer::sum;
        DoubleUnaryOperator doubles = Math::sqrt;
        LongSupplier longs = () -> 1L << 50;
        BooleanSupplier booleans = list::isEmpty;
        Shorts shorts = s -> (short) (s + 1);
        Bytes bytes = b -> (byte) (b + 1);
        Chars chars = Character::toUpperCase;
        Floats floats = f -> f / 2;
        Many many = Main::many;
        ToComparable boxToInterface = Math::abs;
        IntFunction<String> boxArgumentToInterface = Main::comparable;
        System.out.println(unboxAndBox.apply(-7));
        System.out.println(unboxAndWiden.applyAsLong(1) + " " + widen.applyAsLong(-1));
        System.out.println(widenResult.applyAsLong(-3) + " " + widenBoxedResult.applyAsDouble(4));
        System.out.println(boxArgument.apply(6) + ", " + object(boxResult.apply(6)));
        dropBoolean.accept("x");
        System.out.println(list + " " + booleans.getAsBoolean());
        dropResult.accept(list);
        System.out.println(list + " " + booleans.getAsBoolean());
        System.out.println(generic.apply(1, 2) + " " + primitive.applyAsInt(3, 4));
        System.out.println(doubles.applyAsDouble(6.25) + " " + longs.getAsLong());
        System.out.println(shorts.get(Short.MAX_VALUE) + " " + bytes.get((byte) 127) + " " + chars.get('q')
                + " " + floats.get(3f));
        System.out.println(many.get(1, 2L << 33, 3.5, "four", true, (byte) -6));
        System.out.println(object(boxToInterface.get(-8)) + ", " + boxArgumentToInterface.apply(9));
        try {
            @SuppressWarnings({"unchecked", "rawtypes"})
            Function<Object, Object> raw = (Function) unboxAndBox;
            raw.apply("not a number");
            System.out.println("no exception for a wrong argument");
        } catch (ClassCastException expected) {
            System.out.println("wrong argument: ClassCastException");
        }
        wrongResult();
        try {
            unboxAndBox.apply(null);
            System.out.println("no exception for a null to unbox");
        } catch (NullPointerException expected) {
            System.out.println("null to unbox: NullPointerException");
        }
    }

    static class Box {
        static int made;
        final String text;

        Box(int i) { this("int " + i); }
        Box(double d) { this("double " + d); }
        Box(String s) { text = s; made++; }
    }

    static class LongBox {
        final long value;

        LongBox(long l) { value = l; }
    }

    static class FloatBox {
        final float value;

        FloatBox(float f) { value = f; }
    }

    static void constructors() {
        System.out.println("-- constructors");
        Function<Integer, Box> unbox = Box::new;
        IntFunction<LongBox> widen = LongBox::new;
        IntFunction<FloatBox> widenToFloat = FloatBox::new;
        Function<Integer, LongBox> unboxAndWiden = LongBox::new;
        ToIntFunction<String> unboxResult = Integer::new;
        Consumer<String> dropResult = Box::new;
        Supplier<Object> asObject = Object::new;
        System.out.println(unbox.apply(1).text + " " + widen.apply(-2).value + " "
                + widenToFloat.apply(3).value + " " + unboxAndWiden.apply(4).value);
        System.out.println(unboxResult.applyAsInt("5") + " " + asObject.get().getClass());
        int before = Box.made;
        dropResult.accept("dropped");
        System.out.println(Box.made - before);
        wrongClass("constructor argument", (Function<String, Box>) Box::new, 6);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void wrongClass(String what, Function f, Object argument) {
        try {
            f.apply(argument);
            System.out.println(what + ": no exception");
        } catch (ClassCastException expected) {
            System.out.println(what + ": ClassCastException");
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void wrongResult() {
        ToIntFunction<Supplier<Integer>> get = Supplier::get;
        Supplier polluted = () -> "no Integer";
        try {
            get.applyAsInt(polluted);
            System.out.println("wrong result: no exception");
        } catch (ClassCastException expected) {
            System.out.println("wrong result: ClassCastException");
        }
    }

    interface Eq<T> {
        boolean equals(T a, T b);

        @Override
        boolean equals(Object o);
    }

    interface Named {
        String name();
    }

    interface NamedShape extends Named {
        String name(int sides);

        @Override
        default String name() {
            return "named " + name(3);
        }
    }

    // Names that the functional method shares with others.
    static void sharedNames() {
        Eq<String> eq = String::equalsIgnoreCase;
        System.out.println(eq.equals("a", "A") + " " + eq.equals(eq) + " " + eq.equals("a"));
        NamedShape shape = (NamedShape & Named) sides -> sides + " sides";
        Named named = shape;
        System.out.println(shape.name(4) + ", " + named.name());
    }

    interface State {
        State next(char c);
    }

    static void ownType() {
        System.out.println("-- a method that returns its interface");
        State[] seen = new State[1];
        State same = c -> null;
        State captures = c -> c == 'x' ? same : seen[0];
        seen[0] = captures;
        System.out.println((captures.next('x') == same) + " " + (captures.next('y') == captures) + " " + same.next('z'));
    }

    interface A<T> {
        void on(T t);
    }

    interface B<T> extends A<T> {
        void on(T t, int n);

        @Override
        default void on(T t) {
            on(t, 0);
        }
    }

    interface C extends B<String> { }

    // Abstract again.
    interface D extends B<String> {
        @Override
        void on(String s);

        @Override
        default void on(String s, int n) {
            on(s + " by default " + n);
        }
    }

    static void inheritedDefaults() {
        C c = (s, n) -> System.out.println("C " + s + " " + n);
        c.on("x");
        c.on("x", 1);
        A<String> a = c;
        a.on("y");
        D d = s -> System.out.println("D " + s);
        d.on("x");
        d.on("x", 1);
        B<String> b = d;
        b.on("y");
        b.on("y", 2);
    }

    interface Shape {
        String name(int sides);

        // Shares the name of the abstract method.
        default String name() {
            return "default(" + name(3) + ")";
        }

        default String name(String prefix, int... sides) {
            return prefix + name() + name(sides[0]) + (this == self());
        }

        default Shape self() {
            return this;
        }

        static String name(Shape s) {
            return "static " + s.name(9);
        }
    }

    interface Top {
        String value();

        default Object describe() {
            Supplier<String> s = () -> "Top " + value();
            return s.get();
        }

        default String overridden() {
            return "Top";
        }
    }

    // Its describe() holds a lambda with the compiler's same name as Top's and an unrelated result.
    interface Bottom extends Top {
        @Override
        default Integer describe() {
            Supplier<Integer> s = () -> value().length();
            return s.get();
        }

        @Override
        default String overridden() {
            return "Bottom, not " + Top.super.overridden();
        }
    }

    interface Narrow extends Function<String, String> {
        @Override
        String apply(String s);
    }

    interface Covariant extends Supplier<Object> {
        @Override
        String get();
    }

    static void defaults() {
        System.out.println("-- default methods");
        Shape shape = sides -> sides + " sides";
        System.out.println(shape.name(4) + ", " + shape.name() + ", " + shape.name("p ", 5) + ", " + Shape.name(shape));
        sharedNames();
        inheritedDefaults();
        Bottom bottom = () -> "bottom";
        Top top = bottom;
        System.out.println(bottom.describe() + ", " + top.describe() + ", " + top.overridden());
        Top plain = () -> "plain";
        System.out.println(plain.describe() + ", " + plain.overridden());
        Function<Integer, Integer> inc = i -> i + 1;
        System.out.println(inc.andThen(i -> i * 10).compose((Integer i) -> i - 5).apply(7));
        Comparator<String> byLength = Comparator.comparing(String::length);
        List<String> words = Arrays.asList("ccc", "a", "bb", "aaa");
        words.sort(byLength.reversed().thenComparing(Comparator.naturalOrder()));
        System.out.println(words);
        Narrow narrow = s -> s + "!";
        Function<String, String> erased = narrow;
        System.out.println(narrow.apply("narrow") + " " + erased.apply("erased"));
        Covariant covariant = () -> "covariant";
        Supplier<Object> supplier = covariant;
        System.out.println(covariant.get() + " " + supplier.get());
    }

    interface Marker { }

    interface MarkerWithDefault {
        default String mark() {
            return "marked " + (this instanceof Runnable);
        }
    }

    static void markers() {
        System.out.println("-- markers");
        Runnable plain = () -> { };
        Runnable marked = (Runnable & Marker & MarkerWithDefault) () -> { };
        Runnable serializable = (Runnable & Serializable) () -> { };
        System.out.println(plain instanceof Marker);
        System.out.println((marked instanceof Marker) + " "
                + ((MarkerWithDefault) marked).mark());
        System.out.println((serializable instanceof Marker) + " " + (serializable instanceof Serializable));
    }

    static void identity() {
        System.out.println("-- identity");
        List<Object> lambdas = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            int n = i;
            Comparator<String> c = (a, b) -> n;
            lambdas.add(c);
        }
        Object first = lambdas.get(0);
        System.out.println(first.equals(first) + " " + first.equals(lambdas.get(1)) + " " + first.equals(null));
        System.out.println((first.hashCode() == System.identityHashCode(first)) + " " + (first.toString() != null));
    }

    @SuppressWarnings("unchecked")
    static <T extends Throwable> void sneak(Throwable t) throws T {
        throw (T) t;
    }

    static void failing(String what, Callable<?> c, Throwable thrown) {
        try {
            c.call();
            System.out.println(what + ": nothing thrown");
        } catch (Throwable t) {
            System.out.println(what + ": " + (t == thrown ? "itself" : t.toString()));
        }
    }

    static void exceptions() {
        System.out.println("-- exceptions");
        RuntimeException unchecked = new IllegalStateException("unchecked");
        Error error = new AssertionError("error");
        IOException checked = new IOException("checked");
        Callable<Object> throwsUnchecked = () -> { throw unchecked; };
        Callable<Object> throwsError = () -> { throw error; };
        Callable<Object> throwsChecked = () -> { throw checked; };
        Runnable undeclared = () -> Main.<RuntimeException>sneak(checked);
        failing("unchecked", throwsUnchecked, unchecked);
        failing("error", throwsError, error);
        failing("declared", throwsChecked, checked);
        // A runtime may wrap this one.
        try {
            undeclared.run();
            System.out.println("undeclared: nothing thrown");
        } catch (Throwable t) {
            boolean arrives = t == checked || t instanceof UndeclaredThrowableException && t.getCause() == checked;
            System.out.println("undeclared: " + (arrives ? "arrives" : t.toString()));
        }
    }

    static void badCallSite(String what, Class<?> type) throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        MethodHandle wide = lookup.findStatic(Main.class, "wide", MethodType.methodType(long.class, long.class));
        try {
            LambdaMetafactory.metafactory(lookup, "get", MethodType.methodType(type),
                    MethodType.methodType(Object.class), wide, MethodType.methodType(Object.class));
            System.out.println(what + ": made");
        } catch (LambdaConversionException e) {
            System.out.println(what + ": LambdaConversionException, has a cause: " + (e.getCause() != null));
        }
    }

    static void badCallSites() throws Throwable {
        System.out.println("-- bad call sites");
        badCallSite("other parameters", Supplier.class);
        badCallSite("no interface", String.class);
    }

    static WeakReference<ClassLoader> runPlugin() throws Exception {
        ClassLoader loader = new PathClassLoader(
                System.getenv("DEX_LOCATION") + "/dine-0012-lambda-ex.jar", Main.class.getClassLoader());
        @SuppressWarnings("unchecked")
        Supplier<Plugin> supplier = (Supplier<Plugin>) loader.loadClass("PluginImpl").newInstance();
        Plugin plugin = supplier.get();
        System.out.println(plugin.twice());
        System.out.println(plugin.getClass().getClassLoader() == loader);
        return new WeakReference<>(loader);
    }

    static void loaders() throws Exception {
        System.out.println("-- loaders");
        WeakReference<ClassLoader> loader = runPlugin();
        for (int i = 0; i < 50 && loader.get() != null; i++) {
            Runtime.getRuntime().gc();
            Runtime.getRuntime().runFinalization();
            Thread.sleep(10);
        }
        System.out.println("collected: " + (loader.get() == null));
    }

    public static void main(String[] args) throws Throwable {
        implementations();
        captures();
        conversions();
        constructors();
        ownType();
        defaults();
        markers();
        identity();
        exceptions();
        badCallSites();
        loaders();
    }
}
