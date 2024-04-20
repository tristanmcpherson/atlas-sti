package com.github.manevolent.atlas.model.storage;

import com.github.manevolent.atlas.ui.behavior.ProgressListener;

public class FolderProjectStorage {



    public static class Factory implements ProjectStorageFactory {
        @Override
        public ProjectStorage createStorage(ProgressListener progressListener) {
            return new ZipProjectStorage(progressListener);
        }
    }

}
