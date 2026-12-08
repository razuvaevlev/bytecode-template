package org.example.fixtures.base;

interface Root {
    void diamond();
}

interface Left extends Root {}

interface Right extends Root {}

interface Converter<T> {
    T convert(T value);
}

public abstract class Base implements Left, Right, Converter<String> {
    int instanceField;
    static int staticField;

    protected void inherited() {}
    void hidden() {}
    public void over(int value) {}
    public static void staticOnly() {}
    private void privateOnly() {}
    public abstract Number covariant();

    public static abstract class Local extends Base {
        @Override
        void hidden() {}
    }
}
