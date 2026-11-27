package io.xpatch.bridge;

import android.content.res.Resources;

public class XResourcesSuperClass extends Resources {
    protected XResourcesSuperClass() {
        super(null, null, null);
        throw new UnsupportedOperationException();
    }

    protected XResourcesSuperClass(ClassLoader classLoader) {
        super(classLoader);
        throw new UnsupportedOperationException();
    }
}