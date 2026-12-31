package com.shovon05.pingport.network;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import com.shovon05.pingport.protocol.ProtocolKeys;
import java.net.InetAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * On-demand NSD resolver for `_pingport._tcp` without holding a multicast lock.
 */
public final class NsdMacResolver {
    public static final class ResolvedEndpoint {
        public final String host;
        public final int port;

        ResolvedEndpoint(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    private NsdMacResolver() {}

    public static ResolvedEndpoint resolveOnce(Context context) {
        NsdManager nsdManager = context.getSystemService(NsdManager.class);
        if (nsdManager == null) {
            return null;
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ResolvedEndpoint> resolved = new AtomicReference<>();

        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                latch.countDown();
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {}

            @Override
            public void onDiscoveryStarted(String serviceType) {}

            @Override
            public void onDiscoveryStopped(String serviceType) {}

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (!serviceInfo.getServiceType().contains(ProtocolKeys.NSD_SERVICE_TYPE)) {
                    return;
                }
                nsdManager.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                    @Override
                    public void onResolveFailed(NsdServiceInfo failedInfo, int errorCode) {}

                    @Override
                    public void onServiceResolved(NsdServiceInfo info) {
                        InetAddress hostAddress = info.getHost();
                        if (hostAddress != null && hostAddress.getHostAddress() != null) {
                            resolved.compareAndSet(
                                    null,
                                    new ResolvedEndpoint(hostAddress.getHostAddress(), info.getPort()));
                            latch.countDown();
                        }
                    }
                });
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {}
        };

        try {
            nsdManager.discoverServices(ProtocolKeys.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            latch.await(ProtocolKeys.READ_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            return null;
        } finally {
            try {
                nsdManager.stopServiceDiscovery(listener);
            } catch (Exception ignored) {
                // Already stopped.
            }
        }
        return resolved.get();
    }
}
