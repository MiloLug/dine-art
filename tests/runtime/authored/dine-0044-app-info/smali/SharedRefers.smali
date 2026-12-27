# SPDX-License-Identifier: MIT
.class public LSharedRefers;
.super Ljava/lang/Object;
# Missing doesn't exist: from target 28 on the verifier leaves the check of the access to the interpreter.
.method public static check(Ljava/lang/Object;)Z
    .registers 2
    instance-of v0, p0, LMissing;
    return v0
.end method
