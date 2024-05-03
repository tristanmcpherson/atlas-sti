package com.github.manevolent.atlas.model;

public class Variant extends AbstractAnchored implements Editable<Variant> {
    private String name;

    public Variant() {

    }

    public void setName(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public static Variant.Builder builder() {
        return new Builder();
    }

    @Override
    public Variant copy() {
        Variant copy = new Variant();
        copy.name = this.name;
        return copy;
    }

    @Override
    public void apply(Variant other) {
        this.name = other.name;
    }

    @Override
    public String toString() {
        return name;
    }

    public static class Builder {
        private final Variant variant = new Variant();

        public Builder withName(String name) {
            this.variant.name = name;
            return this;
        }

        public Variant build() {
            return variant;
        }
    }
}
