package com.shovon05.pingport.network;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import com.shovon05.pingport.protocol.ProtocolKeys;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * On-demand NSD resolver for `_pingport._tcp` without holding a multicast lock.
 * Strongly prefers IPv4 over IPv6 link-local addresses (`fe80::...`) so background/Doze
 * dials from Android to Mac stay reliable.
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

    private static final long IPV4_GRACE_WAIT_MS = 1200L;

    private NsdMacResolver() {}

    public static ResolvedEndpoint resolveOnce(Context context) {
        NsdManager nsdManager = context.getSystemService(NsdManager.class);
        if (nsdManager == null) {
            return null;
        }
        CountDownLatch ipv4Latch = new CountDownLatch(1);
        CountDownLatch anyLatch = new CountDownLatch(1);
        AtomicReference<ResolvedEndpoint> ipv4Resolved = new AtomicReference<>();
        AtomicReference<ResolvedEndpoint> fallbackResolved = new AtomicReference<>();

        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                anyLatch.countDown();
                ipv4Latch.countDown();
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
                        if (hostAddress == null || hostAddress.getHostAddress() == null) {
                            return;
                        }
                        ResolvedEndpoint endpoint =
                                new ResolvedEndpoint(hostAddress.getHostAddress(), info.getPort());
                        if (hostAddress instanceof Inet4Address) {
                            ipv4Resolved.compareAndSet(null, endpoint);
                            anyLatch.countDown();
                            ipv4Latch.countDown();
                        } else {
                            fallbackResolved.compareAndSet(null, endpoint);
                            anyLatch.countDown();
                        }
                    }
                });
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {}
        };

        try {
            nsdManager.discoverServices(ProtocolKeys.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            boolean gotAny = anyLatch.await(ProtocolKeys.READ_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS);
            if (gotAny && ipv4Resolved.get() == null) {
                // Give IPv4 a brief grace window if an IPv6 link-local record arrived first.
                ipv4Latch.await(IPV4_GRACE_WAIT_MS, TimeUnit.MILLISECONDS);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            try {
                nsdManager.stopServiceDiscovery(listener);
            } catch (Exception ignored) {
                // Already stopped.
            }
        }
        ResolvedEndpoint best = ipv4Resolved.get();
        return best != null ? best : fallbackResolved.get();
    }
}
