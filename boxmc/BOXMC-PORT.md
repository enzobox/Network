# BoxMC patch on CloudburstMC/Network

Branch `boxmc/bug1036-turn-address`, off `4a2b741` = the `2.0.0.CR6-20261203.181844-28` snapshot that
Geyser 2.12.2-b1326 (`GeyserMC/Geyser@e2dc75b`) ships.

**BUG-1036.** Our Xbox friends-list broadcaster relays each join's offer to Geyser's HTTP signaling over a
container bridge, so the signaling peer is our own bridge gateway. Since `7e6cf00` a join whose selected ICE
pair runs through a TURN relay reports the signaling address, so ~1 in 20 friends-list joins reached the
server with the bridge address (shared by all of them).

Change (`NetherNetChannel`, `RemoteCandidates`):
- a `SIGNALING` address in private or loopback scope is not trusted to name the peer;
- for a TURN pair without a trusted signaling address, report the public address the selected relay
  candidate names as `raddr`, else the first public `srflx` candidate, else the relay itself;
- one INFO line per TURN join says which was reported (no address in it).

Direct ICE pairs and trusted (public, proxied, host-given) signaling addresses are unchanged. The `raddr`/`srflx`
address is the peer's own claim, like the relay's type already was.

Deployed as a two-class swap into the released Geyser jar (both classes compiled with
`javac --release 17 -cp <geyser jar>`; inner classes compile to identical bytecode and are not swapped).
`boxmc/Bug1036Check.java` is the logic check, run with the patched classes ahead of the Geyser jar.
