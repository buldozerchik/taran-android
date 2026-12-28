#!/usr/bin/env bash
# Taran Android SSH RPC. Each fixed UDP route owns one directory, unit and nft table.
set -Eeuo pipefail
export PATH=/usr/sbin:/usr/bin:/sbin:/bin LC_ALL=C
umask 077

fail() {
    printf '{"proto":3,"result":"err","code":"%s"}\n' "$1"
    exit 1
}
ok() { printf '{"proto":3,"result":"ok","data":{"id":"%s","action":"%s"}}\n' "$id" "$action"; }
port_number() { [[ $1 =~ ^[1-9][0-9]{0,4}$ ]] && (( $1 <= 65535 )); }
public_ip() {
    local a b c d part
    [[ $1 =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] || return 1
    IFS=. read -r a b c d <<< "$1"
    for part in "$a" "$b" "$c" "$d"; do
        [[ $part =~ ^(0|[1-9][0-9]{0,2})$ ]] && (( part <= 255 )) || return 1
    done
    (( a > 0 && a < 224 && a != 10 && a != 127 &&
       !(a == 100 && b >= 64 && b <= 127) && !(a == 169 && b == 254) &&
       !(a == 172 && b >= 16 && b <= 31) && !(a == 192 && (b == 168 ||
          (b == 0 && (c == 0 || c == 2)) || (b == 88 && c == 99))) &&
       !(a == 198 && ((b >= 18 && b <= 19) || (b == 51 && c == 100))) &&
       !(a == 203 && b == 0 && c == 113) ))
}

# Only the validated values below become part of these files. No user-supplied shell.
rules() {
    cat <<NFT
add table ip $table
flush table ip $table
table ip $table {
    chain prerouting {
        type nat hook prerouting priority -101; policy accept;
        fib daddr type local udp dport $port counter dnat to $dest:$dport
    }
    chain postrouting {
        type nat hook postrouting priority 99; policy accept;
        ct status dnat ct original proto-dst $port ip daddr $dest udp dport $dport counter masquerade
    }
}
NFT
}

helper() {
    printf '#!/bin/bash\nset -eu\nexport PATH=/usr/sbin:/usr/bin:/sbin:/bin LC_ALL=C\n'
    printf 'dir=%s\ntable=%s\nport=%s\ndest=%s\ndport=%s\nid=%s\n' "$dir" "$table" "$port" "$dest" "$dport" "$id"
    cat <<'SH'
# Permit only this translated flow and its replies. Keep UFW and Docker's own rules intact.
rule=(-p udp -m conntrack --ctproto udp --ctstate DNAT --ctorigdstport "$port"
      --ctreplsrc "$dest" --ctreplsrcport "$dport" -m comment --comment "taran-$id" -j ACCEPT)
filter() { iptables -w 10 "$1" FORWARD "${rule[@]}"; }
case "$1" in
up)
    nft -c -f "$dir/rules.nft"
    sysctl -q -w net.ipv4.ip_forward=1
    nft -f "$dir/rules.nft"
    filter -C 2>/dev/null || filter -I
    ;;
check)
    [[ $(sysctl -n net.ipv4.ip_forward) == 1 ]]
    nft -n list chain ip "$table" prerouting | grep -F "dnat to $dest:$dport" | grep -Fq "udp dport $port "
    nft -n list chain ip "$table" postrouting | grep -Fq 'masquerade'
    filter -C
    ;;
down)
    # Fail on an unavailable firewall instead of reporting a false removal.
    tables=$(nft list tables)
    if grep -Fxq "table ip $table" <<< "$tables"; then nft delete table ip "$table"; fi
    iptables -w 10 -S FORWARD >/dev/null
    if filter -C 2>/dev/null; then filter -D; fi
    ;;
*) exit 2 ;;
esac
SH
}

unit_file() {
    cat <<UNIT
# taran-cascade $id
[Unit]
Description=Taran UDP cascade $port
Wants=network-online.target
After=network-online.target nftables.service ufw.service docker.service
PartOf=docker.service

[Service]
Type=oneshot
RemainAfterExit=yes
ExecStart=/bin/bash $dir/manage up
ExecReload=/bin/bash $dir/manage up
ExecStop=/bin/bash $dir/manage down

[Install]
WantedBy=multi-user.target
UNIT
}

check_route() {
    systemctl is-enabled --quiet "$unit" && systemctl is-active --quiet "$unit" &&
        bash "$dir/manage" check >/dev/null 2>&1
}

cleanup_route() {
    if [[ -f $unit_path ]]; then
        systemctl disable --now "$unit" >/dev/null 2>&1 || return 1
    fi
    if [[ -f $dir/manage ]]; then bash "$dir/manage" down || return 1; fi
    rm -f -- "$unit_path" "$dir/manage" "$dir/rules.nft" || return 1
    systemctl daemon-reload || return 1
    rm -f -- "$dir/owner" && rmdir -- "$dir"
}

ensure_tools() {
    local tool need=()
    for tool in nft iptables ss ip sysctl; do
        if ! command -v "$tool" >/dev/null; then need+=( "$tool" ); fi
    done
    if (( ${#need[@]} > 0 )); then
        command -v apt-get >/dev/null || fail unsupported
        export DEBIAN_FRONTEND=noninteractive
        apt-get -o DPkg::Lock::Timeout=45 update -qq </dev/null >&2 || fail packages
        apt-get -o DPkg::Lock::Timeout=45 install -y -qq --no-install-recommends \
            nftables iptables iproute2 procps </dev/null >&2 || fail packages
    fi
}

apply_route() {
    ensure_tools
    local route sockets current
    route=$(ip -4 route get "$dest") || fail target
    [[ $route != local\ * && $route != *" dev lo "* ]] || fail target
    sockets=$(ss -Hlun "sport = :$port") || fail firewall
    [[ -z $sockets ]] || fail port_busy
    current=$(nft list tables) || fail firewall
    if [[ ! -f $dir/owner ]]; then
        if grep -Fxq "table ip $table" <<< "$current"; then fail conflict; fi
        # A published Docker port may have no socket when userland-proxy is off.
        local nat
        nat=$(nft -n list ruleset) || fail firewall
        if grep -Eq "udp dport $port([^0-9].*)?(dnat|redirect)" <<< "$nat"; then fail port_busy; fi
        mkdir -p -- "$dir"
        printf '%s\n' "$signature" > "$dir/owner"
        created=1
    fi
    rules > "$dir/rules.nft.new"
    nft -c -f "$dir/rules.nft.new" || fail firewall
    helper > "$dir/manage.new"
    unit_file > "$dir/unit.new"
    mv -f -- "$dir/rules.nft.new" "$dir/rules.nft"
    mv -f -- "$dir/manage.new" "$dir/manage"
    mv -f -- "$dir/unit.new" "$unit_path"
    systemctl daemon-reload
    systemctl enable "$unit" >/dev/null 2>&1 || fail service
    systemctl reload-or-restart "$unit" >/dev/null 2>&1 || fail service
    check_route || fail inactive
}

finish() {
    local rc=$?
    trap - EXIT
    if (( rc != 0 && created )); then
        rm -f -- "$dir/manage.new" "$dir/unit.new" "$dir/rules.nft.new"
        cleanup_route >/dev/null 2>&1 || fail cleanup
    fi
    exit "$rc"
}

main() {
    [[ $# == 5 ]] || fail bad_arg
    action=$1 id=$2 port=$3 dest=$4 dport=$5
    [[ $action =~ ^(apply|check|remove)$ && $id =~ ^[a-f0-9]{32}$ ]] || fail bad_arg
    port_number "$port" && (( port >= 1024 )) && public_ip "$dest" && port_number "$dport" || fail bad_arg
    (( EUID == 0 )) || fail needs_root
    [[ -d /run/systemd/system ]] && command -v systemctl >/dev/null && command -v flock >/dev/null || fail unsupported

    dir="/etc/taran-cascade/$port"
    unit="taran-cascade-$port.service"
    unit_path="/etc/systemd/system/$unit"
    table="taran_cascade_$port"
    signature="$id $port $dest $dport"
    created=0
    exec 9>/run/taran-cascade.lock
    flock -w 30 9 || fail busy
    if [[ -e $dir || -e $unit_path ]]; then
        [[ -f $dir/owner && $(cat "$dir/owner") == "$signature" ]] || fail conflict
        if [[ -e $unit_path ]]; then
            grep -Fxq "# taran-cascade $id" "$unit_path" || fail conflict
        fi
    elif [[ $action == remove ]]; then
        ok
        return
    elif [[ $action != apply ]]; then
        fail inactive
    fi
    trap finish EXIT
    trap 'fail internal' ERR
    case "$action" in
        apply) apply_route ;;
        check) check_route || fail inactive ;;
        remove) cleanup_route || fail cleanup ;;
    esac
    ok
}
main "$@"
