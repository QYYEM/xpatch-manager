package io.github.libxposed.api.utils;

import java.io.Closeable;

@SuppressWarnings("unused")
public interface DexParser extends Closeable {

    int NO_INDEX = 0xffffffff;

    interface Array {

        Value[] getValues();
    }

    interface Annotation {

        int getVisibility();

        TypeId getType();

        Element[] getElements();
    }

    interface Value {

        byte[] getValue();

        int getValueType();
    }

    interface Element extends Value {

        StringId getName();
    }

    interface Id<Self> extends Comparable<Self> {

        int getId();
    }

    interface TypeId extends Id<TypeId> {

        StringId getDescriptor();
    }

    interface StringId extends Id<StringId> {

        String getString();
    }

    interface FieldId extends Id<FieldId> {

        TypeId getType();

        TypeId getDeclaringClass();

        StringId getName();
    }

    interface MethodId extends Id<MethodId> {

        TypeId getDeclaringClass();

        ProtoId getPrototype();

        StringId getName();
    }

    interface ProtoId extends Id<ProtoId> {

        StringId getShorty();

        TypeId getReturnType();

        TypeId[] getParameters();
    }

    StringId[] getStringId();

    TypeId[] getTypeId();

    FieldId[] getFieldId();

    MethodId[] getMethodId();

    ProtoId[] getProtoId();

    Annotation[] getAnnotations();

    Array[] getArrays();

    interface EarlyStopVisitor {

        boolean stop();
    }

    interface MemberVisitor extends EarlyStopVisitor {
    }

    interface ClassVisitor extends EarlyStopVisitor {

        MemberVisitor visit(int clazz, int accessFlags, int superClass, int[] interfaces, int sourceFile, int[] staticFields, int[] staticFieldsAccessFlags, int[] instanceFields, int[] instanceFieldsAccessFlags, int[] directMethods, int[] directMethodsAccessFlags, int[] virtualMethods, int[] virtualMethodsAccessFlags, int[] annotations);
    }

    interface FieldVisitor extends MemberVisitor {

        void visit(int field, int accessFlags, int[] annotations);
    }

    interface MethodVisitor extends MemberVisitor {

        MethodBodyVisitor visit(int method, int accessFlags, boolean hasBody, int[] annotations, int[] parameterAnnotations);
    }

    interface MethodBodyVisitor {

        void visit(int method, int accessFlags, int[] referredStrings, int[] invokedMethods, int[] accessedFields, int[] assignedFields, byte[] opcodes);
    }

    void visitDefinedClasses(ClassVisitor visitor) throws IllegalStateException;
}
