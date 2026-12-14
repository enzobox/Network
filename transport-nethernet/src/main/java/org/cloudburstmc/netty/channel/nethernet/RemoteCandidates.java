/*
 * Copyright 2026 CloudburstMC
 *
 * CloudburstMC licenses this file to you under the Apache License,
 * version 2.0 (the "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at:
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 */

package org.cloudburstmc.netty.channel.nethernet;

import io.netty.util.internal.logging.InternalLogger;
import io.netty.util.internal.logging.InternalLoggerFactory;
import org.cloudburstmc.netty.util.nethernet.EndpointAddress;
import org.cloudburstmc.netty.util.nethernet.SdpUtil;
import org.jspecify.annotations.Nullable;
import tel.schich.libdatachannel.PeerConnection;
import tel.schich.libdatachannel.SessionDescriptionType;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Applies the remote side's candidates to one peer connection, and remembers which of them are TURN relays.
 */
final class RemoteCandidates {
    private static final InternalLogger log = InternalLoggerFactory.getInstance(RemoteCandidates.class);
    /** Taken from the description, and again from trickling, far more than a peer gathers. */
    static final int MAX_CANDIDATES = 32;

    private final PeerConnection peer;
    private final String connectionId;
    private final boolean ipOnly;
    private final int limit;
    private final AtomicInteger trickled = new AtomicInteger();
    /** Kept whether applied or not, as one arriving through a PROXY protocol relay is only ever peer reflexive. */
    private final Set<InetSocketAddress> relays = ConcurrentHashMap.newKeySet();
    /**
     * The public address each TURN relay names as its related address, which is where the TURN server saw the
     * peer when it allocated the relay. The peer's own claim, like the relay's type.
     */
    private final Map<InetSocketAddress, InetSocketAddress> relayOrigins = new ConcurrentHashMap<>();
    /** The first public address the peer named as server reflexive. The peer's own claim too. */
    private volatile @Nullable InetSocketAddress reflexive;

    private RemoteCandidates(PeerConnection peer, String connectionId, boolean ipOnly, int limit) {
        this.peer = peer;
        this.connectionId = connectionId;
        this.ipOnly = ipOnly;
        this.limit = limit;
    }

    /**
     * For a server, which takes only IP literals, at most {@link #MAX_CANDIDATES} of them from the offer and again
     * from trickling.
     */
    static RemoteCandidates server(PeerConnection peer, String connectionId) {
        return new RemoteCandidates(peer, connectionId, true, MAX_CANDIDATES);
    }

    /**
     * For a server behind PROXY protocol relays, which takes none, so it only answers the checks a
     * peer sends through its relay and never contacts the peer directly.
     */
    static RemoteCandidates relayed(PeerConnection peer, String connectionId) {
        return new RemoteCandidates(peer, connectionId, true, 0);
    }

    /**
     * For a client, which takes what the server sends as it is. A server may name a host inside its own network, such
     * as a cluster DNS name, for libdatachannel to resolve.
     */
    static RemoteCandidates client(PeerConnection peer, String connectionId) {
        return new RemoteCandidates(peer, connectionId, false, MAX_CANDIDATES);
    }

    /**
     * Applies the remote description, keeping the candidates {@link #trickle} would take.
     */
    void setDescription(String sdp, SessionDescriptionType type) {
        sdp.lines().forEach(this::noteRelay);
        this.peer.setRemoteDescription(this.ipOnly ? SdpUtil.withIpCandidates(sdp, this.limit) : sdp, type);
    }

    /**
     * Applies a candidate the remote side trickled.
     */
    void trickle(String candidate) {
        noteRelay(candidate);
        if (this.ipOnly && (!SdpUtil.hasIpAddress(candidate) || this.trickled.incrementAndGet() > this.limit)) {
            log.debug("Ignoring remote candidate for {}: {}", this.connectionId, candidate);
            return;
        }
        this.add(candidate);
    }

    /**
     * Whether the remote side named this endpoint as one of its TURN relays.
     */
    boolean isRelay(InetSocketAddress endpoint) {
        return this.relays.contains(endpoint);
    }

    /**
     * Where the peer says it is when it reaches this side through {@code relay}: the relay's public related
     * address, else the first public server reflexive address it named, else null.
     */
    @Nullable InetSocketAddress claimedOrigin(@Nullable InetSocketAddress relay) {
        InetSocketAddress origin = relay == null ? null : this.relayOrigins.get(relay);
        return origin != null ? origin : this.reflexive;
    }

    private void noteRelay(String candidate) {
        InetSocketAddress relay = SdpUtil.relayEndpoint(candidate);
        if (relay != null && this.relays.size() < MAX_CANDIDATES) {
            this.relays.add(relay);
        }
        noteOrigin(candidate, relay);
    }

    private void noteOrigin(String candidate, @Nullable InetSocketAddress relay) {
        boolean line = candidate.startsWith("a=candidate:") || candidate.startsWith("candidate:");
        String[] parts = candidate.trim().split(" ");
        if (!line || parts.length < 8 || !"typ".equals(parts[6])) {
            return;
        }
        if (relay != null) {
            for (int i = 8; i + 3 < parts.length; i += 2) {
                if ("raddr".equals(parts[i]) && "rport".equals(parts[i + 2])) {
                    InetSocketAddress origin = publicEndpoint(parts[i + 1], parts[i + 3]);
                    if (origin != null && this.relayOrigins.size() < MAX_CANDIDATES) {
                        this.relayOrigins.putIfAbsent(relay, origin);
                    }
                    return;
                }
            }
        } else if (this.reflexive == null && "srflx".equals(parts[7])) {
            this.reflexive = publicEndpoint(parts[4], parts[5]);
        }
    }

    /** An IP literal and port that are globally reachable, or null. Never a name, so nothing is looked up. */
    private static @Nullable InetSocketAddress publicEndpoint(String address, String port) {
        try {
            InetAddress ip = EndpointAddress.parse(address);
            int number = Integer.parseInt(port);
            if (number < 0 || number > 65535 || EndpointAddress.scope(ip) != EndpointAddress.Scope.PUBLIC) {
                return null;
            }
            return new InetSocketAddress(ip, number);
        } catch (NumberFormatException | UnknownHostException notAnEndpoint) {
            return null;
        }
    }

    /**
     * Applies a candidate, logging rather than throwing once the peer is gone.
     */
    void add(String candidate) {
        log.trace("Applying remote candidate for {}: {}", this.connectionId, candidate);
        try {
            this.peer.addRemoteCandidate(candidate);
        } catch (Exception e) {
            log.debug("Failed to apply remote candidate for {} (connection likely closed): {}",
                    this.connectionId, e.toString());
        }
    }
}