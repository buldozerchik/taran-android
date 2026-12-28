#!/usr/bin/env bash
# Unprivileged integration test. Only the temporary copy can run, with a fake root and mock tools.
set -euo pipefail
src="$(cd "$(dirname "$0")/../.." && pwd)/app/src/main/assets/cascade.sh"
bash -n "$src"
base=$(cd "${TMPDIR:-/tmp}" && pwd -P)
lab=$(mktemp -d "$base/taran-test.XXXXXXXX")
cd "$lab"
cleanup() {
    [[ $lab == "$base"/taran-test.???????? && $(pwd -P) == "$lab" ]] || return 1
    cd "$base"
    find "$lab" -depth -delete
}
trap cleanup EXIT
mkdir -p box/etc/systemd/system box/run/systemd/system bin
sed -e 's|/etc/taran-cascade|box/etc/taran-cascade|g' \
    -e 's|/etc/systemd/system|box/etc/systemd/system|g' \
    -e 's|/run/|box/run/|g' \
    -e 's/(( EUID == 0 ))/true/' \
    -e 's|PATH=/usr/sbin:/usr/bin:/sbin:/bin|PATH="$PWD/bin:/usr/bin:/bin"|' "$src" > test.sh
grep -Fq 'dir="box/etc/taran-cascade/$port"' test.sh
grep -Fq 'unit_path="box/etc/systemd/system/$unit"' test.sh
grep -Fq 'exec 9>box/run/taran-cascade.lock' test.sh
cat > bin/tool <<'MOCK'
#!/usr/bin/env bash
set -eu
case ${0##*/} in
flock) ;;
ss) if [[ -e box/busy ]]; then echo socket; fi ;;
ip) echo "$4 via 1.2.3.1 dev eth0" ;;
sysctl) [[ $1 == -n ]] && echo 1 || true ;;
apt-get) exit 99 ;;
nft)
    [[ $1 == -n ]] && shift
    case "$1 $2" in
        "list tables")
            for f in box/taran_cascade_*; do
                if [[ -f $f ]]; then echo "table ip ${f##*/}"; fi
            done ;;
        "list ruleset") if [[ -e box/nat ]]; then cat box/nat; fi ;;
        "list chain") cat "box/$4" ;;
        "delete table") rm -- "box/$4" ;;
        "-c -f") [[ ! -f box/reject && -s $3 ]] ;;
        *) [[ $1 == -f ]]; cp "$2" "box/$(awk '/^add table/{print $4}' "$2")" ;;
    esac ;;
iptables)
    [[ $3 == -S ]] && exit 0
    file="box/filter-${*: -3:1}"
    case $3 in
        -C) [[ -f $file ]] ;;
        -I) printf '%s\n' "$*" > "$file" ;;
        -D) rm -- "$file" ;;
        *) exit 96 ;;
    esac ;;
systemctl)
    name=${!#}
    port=${name#taran-cascade-}
    port=${port%.service}
    file="box/etc/taran-cascade/$port/manage"
    case $1 in
        daemon-reload) ;;
        enable) touch "box/$name.enabled" ;;
        reload-or-restart)
            bash "$file" up
            [[ ! -e box/unit_failure ]] || exit 1
            touch "box/$name.active" ;;
        is-active) [[ -f box/$name.active ]] ;;
        is-enabled) [[ -f box/$name.enabled ]] ;;
        disable)
            if [[ -f box/$name.active ]]; then bash "$file" down; fi
            rm -f -- "box/$name.active" "box/$name.enabled" ;;
        *) exit 95 ;;
    esac ;;
*) exit 94 ;;
esac
MOCK
for command in systemctl nft iptables ss ip sysctl apt-get flock; do
    cp bin/tool "bin/$command"
    chmod +x "bin/$command"
done

run() {
    local expected=$1 result rc=0
    shift
    result=$(bash -s -- "$@" < test.sh) || rc=$?
    if [[ $expected == ok ]]; then
        [[ $rc == 0 && $result == *"\"action\":\"$1\""* && $result == *"\"id\":\"$2\""* ]] ||
            { echo "Failed: $* -> $rc $result"; exit 1; }
    else
        [[ $rc != 0 && $result == *"\"code\":\"$expected\""* ]] ||
            { echo "Expected $expected: $* -> $rc $result"; exit 1; }
    fi
}

id=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
other=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
first=("$id" 32320 1.2.3.4 53530)
second=("$other" 32321 2.3.4.5 53530)
run bad_arg apply "$id" 32320 169.254.169.254 1234
run bad_arg apply "$id" 32320 10.0.0.1 53530
run bad_arg apply "$id" 32320 '1.2.3.4;false' 53530
run bad_arg apply "$id" 80 1.2.3.4 1
run bad_arg apply "$id" 32320 1.2.3.4 65536
run bad_arg apply "../wrong" 32320 1.2.3.4 53530
run inactive check "${first[@]}"
touch box/busy
run port_busy apply "${first[@]}"
rm box/busy
echo 'udp dport 32320 dnat to 1.2.3.4:55' > box/nat
run port_busy apply "${first[@]}"
rm box/nat
touch box/reject
run firewall apply "${first[@]}"
[[ ! -e box/etc/taran-cascade/32320 ]]
rm box/reject
touch box/unit_failure
run service apply "${first[@]}"
[[ ! -e box/etc/taran-cascade/32320 && ! -e box/taran_cascade_32320 ]]
rm box/unit_failure
run ok apply "${first[@]}"
run ok check "${first[@]}"
run ok apply "${first[@]}"
run ok apply "${second[@]}"
[[ -f box/etc/taran-cascade/32320/owner && -f box/etc/taran-cascade/32321/owner ]]
[[ $(find box/etc/taran-cascade -mindepth 1 -maxdepth 1 -type d | wc -l) -eq 2 ]]
run conflict remove "$other" 32320 1.2.3.4 53530
run conflict apply "$id" 32320 1.2.3.4 53531
grep -q 'udp dport 32320 counter dnat to 1.2.3.4:53530' box/taran_cascade_32320
grep -q 'ct original proto-dst 32320 ip daddr 1.2.3.4 udp dport 53530 counter masquerade' box/taran_cascade_32320
grep -q 'WantedBy=multi-user.target' box/etc/systemd/system/taran-cascade-32320.service
grep -q -- '--ctorigdstport 32320 --ctreplsrc 1.2.3.4 --ctreplsrcport 53530' "box/filter-taran-$id"
rm box/taran_cascade_32320
run inactive check "${first[@]}"
run ok apply "${first[@]}"
run ok remove "${first[@]}"
run ok remove "${first[@]}"
[[ ! -e box/taran_cascade_32320 && ! -e box/etc/systemd/system/taran-cascade-32320.service ]]
[[ ! -e box/filter-taran-$id ]]
run ok check "${second[@]}"
run ok remove "${second[@]}"
echo 'Cascade lifecycle and rollback checks passed'
