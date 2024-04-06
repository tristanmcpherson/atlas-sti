package com.github.manevolent.atlas.checked;

public interface CheckedRunnable extends Runnable {

    @Override
    default void run() {
        try {
            runChecked();
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    void runChecked() throws Exception;

}
