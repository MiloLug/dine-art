# SPDX-License-Identifier: MIT
.class LApps$UnbalancedEndless;
.super Ljava/lang/Object;
.implements LProbe$App;

.method constructor <init>()V
    .registers 1
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method

.method public run(LProbe;)V
    .registers 4
    iget-object v0, p1, LProbe;->lock:Ljava/lang/Object;
    monitor-enter v0
    :again
    invoke-static {p1}, LApps;->ready(LProbe;)V
    goto :again
.end method
