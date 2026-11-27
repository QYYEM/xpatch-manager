package io.xpatch.bridge;

import android.content.res.Resources;
import android.content.res.TypedArray;

public class XTypedArraySuperClass extends TypedArray {
    protected XTypedArraySuperClass(Resources resources) {
        super(resources);
        throw new UnsupportedOperationException();
    }
}