package org.example.fixtures.client;

import org.example.fixtures.base.Base;

public class Types {
    public static abstract class Middle extends Base {}

    public static class Child extends Middle {
        int field;

        @Override
        public void diamond() {}

        @Override
        public void inherited() {}

        @Override
        public Integer covariant() {
            return 0;
        }

        @Override
        public String convert(String value) {
            return value;
        }

        public void hidden() {}
        public void over(String value) {}
        public void privateOnly() {}
        public static void staticOnly() {}
    }

    public enum StandaloneEnum { VALUE }

    public record StandaloneRecord(int value) {}
}
