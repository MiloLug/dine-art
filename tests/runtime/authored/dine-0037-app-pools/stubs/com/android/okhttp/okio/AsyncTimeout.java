// SPDX-License-Identifier: MIT
package com.android.okhttp.okio;

public class AsyncTimeout extends Timeout {
    public final void enter() {}
    public final boolean exit() { return false; }
    protected void timedOut() {}
}
