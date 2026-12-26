/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package com.squareup.okhttp;

import java.lang.ref.PerApp;
import libcore.net.event.NetworkEventDispatcher;
import libcore.net.event.NetworkEventListener;

/**
 * A provider of the shared Android {@link ConnectionPool}. This class is aware of network
 * configuration change events: When the network configuration changes the pool object is discarded
 * and a later calls to {@link #get()} will return a new pool.
 */
public class ConfigAwareConnectionPool {

  private static final long CONNECTION_POOL_DEFAULT_KEEP_ALIVE_DURATION_MS = 5 * 60 * 1000; // 5 min

  private static final PerApp<ConfigAwareConnectionPool> INSTANCE =
      new PerApp<ConfigAwareConnectionPool>() {
        @Override protected ConfigAwareConnectionPool make() {
          return new ConfigAwareConnectionPool();
        }

        @Override protected void close(ConfigAwareConnectionPool pool) {
          pool.close();
        }
      };

  private final int maxIdleConnections;
  private final long keepAliveDurationMs;
  private final NetworkEventDispatcher networkEventDispatcher;

  /** Registered with the first ConnectionPool. */
  private NetworkEventListener networkEventListener;

  /** The run of the app that has this pool has ended. */
  private boolean closed;

  private ConnectionPool connectionPool;

  /** Visible for testing. Use {@link #getInstance()} */
  protected ConfigAwareConnectionPool(NetworkEventDispatcher networkEventDispatcher) {
    this.networkEventDispatcher = networkEventDispatcher;
    String keepAliveProperty = System.getProperty("http.keepAlive");
    String keepAliveDurationProperty = System.getProperty("http.keepAliveDuration");
    String maxIdleConnectionsProperty = System.getProperty("http.maxConnections");
    keepAliveDurationMs = (keepAliveDurationProperty != null
        ? Long.parseLong(keepAliveDurationProperty)
        : CONNECTION_POOL_DEFAULT_KEEP_ALIVE_DURATION_MS);
    if (keepAliveProperty != null && !Boolean.parseBoolean(keepAliveProperty)) {
      maxIdleConnections = 0;
    } else if (maxIdleConnectionsProperty != null) {
      maxIdleConnections = Integer.parseInt(maxIdleConnectionsProperty);
    } else {
      maxIdleConnections = 5;
    }
  }

  private ConfigAwareConnectionPool() {
    this(NetworkEventDispatcher.getInstance());
  }

  public static ConfigAwareConnectionPool getInstance() {
    return INSTANCE.get();
  }

  /**
   * Returns the current {@link ConnectionPool} to use.
   */
  public synchronized ConnectionPool get() {
    if (connectionPool == null) {
      // Only register the listener once the first time a ConnectionPool is created.
      if (networkEventListener == null) {
        networkEventListener = new NetworkEventListener() {
          @Override
          public void onNetworkConfigurationChanged() {
            synchronized (ConfigAwareConnectionPool.this) {
              // If the network config has changed then existing pooled connections should not be
              // re-used. By setting connectionPool to null it ensures that the next time
              // getConnectionPool() is called a new pool will be created.
              if (!closed) connectionPool = null;
            }
          }
        };
        networkEventDispatcher.addListener(networkEventListener);
      }
      connectionPool = new ConnectionPool(maxIdleConnections, keepAliveDurationMs);
    }
    return connectionPool;
  }

  private synchronized void close() {
    closed = true;
    get().drop();
    networkEventDispatcher.removeListener(networkEventListener);
  }
}
