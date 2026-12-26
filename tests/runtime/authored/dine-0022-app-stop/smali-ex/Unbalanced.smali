# SPDX-License-Identifier: MIT
# Methods that enter a monitor and never exit it: ART counts their locks and releases them at the end.
.class LApps$UnbalancedEnds;
.super Ljava/lang/Object;
.implements LProbe$App;

.method constructor <init>()V
    .registers 1
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method

.method public run(LProbe;)V
    .registers 3
    :try_start
    invoke-static {p1}, LApps$UnbalancedEnds;->enter(LProbe;)V
    :try_end
    .catchall {:try_start .. :try_end} :went_on
    :went_on
    nop
    goto :went_on
.end method

.method static enter(LProbe;)V
    .registers 2
    sget-object v0, LShared;->UNBALANCED:Ljava/lang/Object;
    monitor-enter v0
    invoke-virtual {p0}, LProbe;->untilGo()V
    return-void
.end method
