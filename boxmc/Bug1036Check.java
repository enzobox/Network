package org.cloudburstmc.netty.channel.nethernet;

import java.net.InetAddress;
import java.net.InetSocketAddress;

/** BUG-1036: run against patched classes ahead of the b1326 jar on the classpath. */
public final class Bug1036Check {
    static int fails;

    static void check(String name, Object got, Object want) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + " -> " + got + (ok ? "" : "  (want " + want + ")"));
    }

    static InetSocketAddress ep(String ip, int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(ip), port);
    }

    public static void main(String[] args) throws Exception {
        InetSocketAddress bridge = ep("172.18.0.1", 45802);
        InetSocketAddress pub = ep("81.2.3.9", 40000);
        InetSocketAddress relay = ep("20.1.2.3", 3478);
        InetSocketAddress player = ep("81.2.3.4", 50000);
        InetSocketAddress ice = ep("81.2.3.4", 50123);
        SourcedAddress sigBridge = new SourcedAddress(bridge, AddressSource.SIGNALING, null);
        SourcedAddress sigLoop = new SourcedAddress(ep("127.0.0.1", 1), AddressSource.SIGNALING, null);
        SourcedAddress sigPub = new SourcedAddress(pub, AddressSource.SIGNALING, null);
        SourcedAddress sigUnknown = SourcedAddress.unknown();
        SourcedAddress turn = new SourcedAddress(relay, AddressSource.TURN, null);
        SourcedAddress direct = new SourcedAddress(ice, AddressSource.ICE, null);

        // reported(): the four-argument rule
        check("bridge+TURN+claim -> claim", NetherNetChannel.reported(sigBridge, turn, false, player).address(), player);
        check("bridge+TURN+claim source", NetherNetChannel.reported(sigBridge, turn, false, player).source(), AddressSource.TURN);
        check("bridge+TURN+claim via", NetherNetChannel.reported(sigBridge, turn, false, player).via(), relay);
        check("bridge+TURN no claim -> relay", NetherNetChannel.reported(sigBridge, turn, false, null).address(), relay);
        check("loopback+TURN no claim -> relay", NetherNetChannel.reported(sigLoop, turn, false, null).address(), relay);
        check("public+TURN+claim -> signaled (upstream rule kept)", NetherNetChannel.reported(sigPub, turn, false, player).address(), pub);
        check("bridge+ICE+claim -> ICE (direct pairs untouched)", NetherNetChannel.reported(sigBridge, direct, false, player).address(), ice);
        check("public+ICE -> ICE", NetherNetChannel.reported(sigPub, direct, false, null).address(), ice);
        check("unknown(Xbox)+TURN+claim -> claim", NetherNetChannel.reported(sigUnknown, turn, false, player).address(), player);
        check("bridge+no pair -> signaled", NetherNetChannel.reported(sigBridge, SourcedAddress.unknown(), false, player).address(), bridge);
        check("3-arg bridge+TURN -> relay (was the bridge)", NetherNetChannel.reported(sigBridge, turn, false).address(), relay);
        check("3-arg public+TURN -> signaled", NetherNetChannel.reported(sigPub, turn, false).address(), pub);

        // RemoteCandidates: what a peer's candidates claim (null peer: add() swallows the failure)
        RemoteCandidates c = RemoteCandidates.server(null, "t1");
        c.trickle("candidate:1 1 udp 2122260223 192.168.1.20 50000 typ host generation 0 ufrag abcd network-id 1 network-cost 10");
        check("no srflx/relay yet -> null", c.claimedOrigin(relay), null);
        c.trickle("candidate:2 1 udp 1686052607 81.2.3.5 50001 typ srflx raddr 192.168.1.20 rport 50000 generation 0 ufrag abcd network-id 1 network-cost 10");
        check("srflx -> fallback for unknown relay", c.claimedOrigin(ep("20.9.9.9", 3478)), ep("81.2.3.5", 50001));
        c.trickle("candidate:3 1 udp 41885439 20.1.2.3 3478 typ relay raddr 81.2.3.4 rport 50000 generation 0 ufrag abcd network-id 1 network-cost 10");
        check("relay raddr -> origin", c.claimedOrigin(relay), player);
        check("relay still known as relay", c.isRelay(relay), true);
        c.trickle("candidate:4 1 udp 41885438 20.1.2.4 3478 typ relay raddr 0.0.0.0 rport 0 generation 0");
        check("relay with hidden raddr -> srflx", c.claimedOrigin(ep("20.1.2.4", 3478)), ep("81.2.3.5", 50001));
        check("null relay -> srflx", c.claimedOrigin(null), ep("81.2.3.5", 50001));

        RemoteCandidates d = RemoteCandidates.server(null, "t2");
        d.trickle("candidate:5 1 udp 1686052607 100.64.3.4 50001 typ srflx raddr 10.0.0.2 rport 50000");
        d.trickle("candidate:6 1 udp 41885439 20.1.2.3 3478 typ relay raddr 10.0.0.2 rport 50000");
        check("CGNAT srflx + private raddr -> null", d.claimedOrigin(relay), null);
        d.trickle("garbage");
        d.trickle("candidate:7 1 udp 1 2a01:4f8:0:1::5 3478 typ relay raddr 2a01:4f8:0:2::9 rport 61000");
        check("IPv6 relay raddr", d.claimedOrigin(ep("2a01:4f8:0:1::5", 3478)), ep("2a01:4f8:0:2::9", 61000));
        d.trickle("candidate:8 1 udp 1 20.1.2.8 3478 typ relay raddr myhost.example rport 1");
        check("name raddr never looked up -> null", d.claimedOrigin(ep("20.1.2.8", 3478)), null);
        d.trickle("candidate:9 1 udp 1 20.1.2.9 3478 typ relay raddr 81.2.3.4");
        check("truncated raddr -> null", d.claimedOrigin(ep("20.1.2.9", 3478)), null);

        RemoteCandidates e = RemoteCandidates.server(null, "t3");
        e.trickle("a=candidate:1 1 UDP 41885439 20.1.2.3 3478 typ relay raddr 81.2.3.4 rport 50000");
        check("a= prefixed SDP line", e.claimedOrigin(relay), player);

        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
