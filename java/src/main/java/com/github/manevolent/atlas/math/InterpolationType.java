package com.github.manevolent.atlas.math;

public enum InterpolationType {

    LINEAR(new LinearInterpolationFunction());

    private final InterpolationFunction function;

    InterpolationType(InterpolationFunction function) {
        this.function = function;
    }

    public InterpolationFunction getFunction() {
        return function;
    }
}
