#!/usr/bin/env bash
# A two-machine LAN inside one Linux box: the host stays in the root network namespace with 10.99.0.1 on a veth,
# the guest runs in its own namespace (mclan-guest) with 10.99.0.2. The guest's 127.0.0.1 is its OWN loopback, so a
# pack URL that names 127.0.0.1 fails for it exactly as it would on a friend's computer. Needs root (CAP_NET_ADMIN)
# and iproute2.   ./lan-net.sh up | down | status
set -eu
NS=${LAN_NETNS:-mclan-guest}
HOST_IP=${LAN_HOST_IP:-10.99.0.1}
GUEST_IP=${LAN_GUEST_IP:-10.99.0.2}
case "${1:-status}" in
  up)
    # a namespace left listed by a reboot or container restart is a stale file that cannot be entered: recreate it
    if ip netns list | grep -qw "$NS" && ! ip netns exec "$NS" true 2>/dev/null; then ip netns del "$NS" 2>/dev/null || true; fi
    ip netns list | grep -qw "$NS" || ip netns add "$NS"
    if ! ip link show mclanh0 >/dev/null 2>&1; then
      ip link add mclanh0 type veth peer name mclang0
      ip link set mclang0 netns "$NS"
      ip addr add "$HOST_IP/24" dev mclanh0
      ip netns exec "$NS" ip addr add "$GUEST_IP/24" dev mclang0
    fi
    ip link set mclanh0 up
    ip netns exec "$NS" ip link set lo up
    ip netns exec "$NS" ip link set mclang0 up
    ip netns exec "$NS" ip route replace default via "$HOST_IP" 2>/dev/null || true
    echo "lan up: host $HOST_IP (mclanh0, root namespace), guest $GUEST_IP (mclang0, namespace $NS)";;
  down)
    ip link del mclanh0 2>/dev/null || true
    ip netns del "$NS" 2>/dev/null || true
    echo "lan down";;
  status)
    ip -br addr show mclanh0 2>/dev/null || echo "mclanh0: absent"
    ip netns exec "$NS" ip -br addr 2>/dev/null || echo "namespace $NS: absent";;
  *) echo "usage: $0 up|down|status" >&2; exit 2;;
esac
