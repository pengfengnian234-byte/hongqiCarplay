#!/bin/sh
# Invoked in the existing instrument connection; no permanent executable is installed.
set -eu
base=/root/hs5-cluster-backups
original=$base/original
input=/tmp/hs5-cluster-input
ias=/usr/lib64/ias/ias-shell.so
kzb=/usr/bin/cluster-hmi/DashBoard_Main.kzb
vm=/usr/libexec/vmdisplay-wayland
service=/usr/lib/systemd/system/wayland_vm.service
names='ias-shell.so DashBoard_Main.kzb vmdisplay-wayland wayland_vm.service'
lock=/tmp/hs5-cluster-file-operation.lock
locked=no
new_original=no
staging=no
fail() { echo "$*" >&2; exit 1; }
digest() {
    h=$(sha256sum < "$1") || return 1
    h=${h%% *}
    case "$h" in ''|*[!0-9a-fA-F]*) return 1;; esac
    test "${#h}" -eq 64 || return 1
    printf '%s\n' "$h"
}
live_path() {
    case "$1" in
        ias-shell.so) echo "$ias";; DashBoard_Main.kzb) echo "$kzb";;
        vmdisplay-wayland) echo "$vm";; wayland_vm.service) echo "$service";;
        *) return 1;;
    esac
}
valid_four() (
    test -d "$1" && test ! -L "$1" || exit 1
    cd "$1" || exit 1
    test -f SHA256SUMS && test ! -L SHA256SUMS || exit 1
    for n in $names; do test -s "$n" && test ! -L "$n" || exit 1; done
    actual=$(for n in $names; do h=$(digest "$n") || exit 1; printf '%s  %s\n' "$h" "$n"; done) || exit 1
    test "$actual" = "$(cat SHA256SUMS)"
)
status() {
    if valid_four "$original"; then echo USER;
    elif test -e "$original" || test -L "$original"; then echo INVALID;
    elif test -e "$base/original-choice" || test -L "$base/original-choice"; then
        if test ! -f "$base/original-choice" || test -L "$base/original-choice"; then echo INVALID; return; fi
        case "$(cat "$base/original-choice")" in SKIP) echo BUNDLED;; *) echo INVALID;; esac
    else echo ASK; fi
}
check_base() {
    test ! -L "$base" || fail '备份路径异常，尚未修改文件'
}
cleanup() {
    if test "$new_original" = yes; then rm -rf "$base/original.new"; fi
    if test "$staging" = yes; then
        for n in $names; do p=$(live_path "$n"); rm -f "$p.hs5-new"; done
    fi
    if test "$locked" = yes; then rm -f "$lock/pid"; rmdir "$lock" 2>/dev/null || :; fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP
take_lock() {
    if ! mkdir "$lock" 2>/dev/null; then
        test -d "$lock" && test ! -L "$lock" && test -f "$lock/pid" && test ! -L "$lock/pid" || fail '仪表文件操作锁未就绪，请稍后重试'
        owner=$(cat "$lock/pid")
        case "$owner" in ''|*[!0-9]*) fail '仪表文件操作锁异常';; esac
        if kill -0 "$owner" 2>/dev/null; then fail '仪表文件操作尚未结束，请稍后重试'; fi
        rm -f "$lock/pid"
        rmdir "$lock" || fail '仪表文件操作锁异常'
        mkdir "$lock" || fail '仪表文件操作尚未结束，请稍后重试'
    fi
    locked=yes
    printf '%s\n' "$$" > "$lock/pid"
}
space() {
    # Reserve 16 MiB for the running system and directory updates, above the full staging size.
    avail=$(df -Pk "$1" | awk 'END {print $4}')
    case "$avail" in ''|*[!0-9]*) fail '无法读取仪表剩余空间，尚未修改文件';; esac
    need=$(( ($2 + 1023) / 1024 + 16384 ))
    test "$avail" -ge "$need" || fail "仪表空间不足：可用 ${avail} KB，需要至少 ${need} KB；尚未替换文件"
}
live_manifest() {
    for n in $names; do
        p=$(live_path "$n")
        test -s "$p" && test ! -L "$p" || return 1
        h=$(sha256sum < "$p") || return 1
        h=${h%% *}
        printf '%s  %s\n' "$h" "$n"
    done
}
modified_kzb() {
    case "$1" in
        4f57f8d4cc12bd3a36147fdc75bc654615b4d703bb33359e92ac4253b26c5edd|985f3be64e16ec29b6018797c391b3c14dc6a7a79427a40936d1a781eb5dd804|5f34bd1a7db68b3b061791855058e4fba4475487b6de45533783a4b3ba4c539b|7678e78d888fd8e770bb08200423ba2858ac7333d9316370696221b1b21aec88|c94c2874f40639bc8d026887b9dd782a9a14f8f19e11777efb492cd96c38b063|4c1596be9eb5f028f2e018010805e400e02ea4a7979fe1248c10b62386107639|5256e6e714eac29e96f498327ee288501ecfbf376dabb2d6fcf3d998c55ecd4c) return 0;;
        *) return 1;;
    esac
}
legacy_cleanup() {
    # Only delete validated App-generated modified profiles, or exact duplicate complete backups.
    # Unique original/custom, incomplete, manual and current original backups are never deleted here.
    removed=0
    reference=
    for d in "$base"/auto-*; do
        valid_four "$d" || continue
        snapshot_contents_only "$d" || continue
        if modified_kzb "$(digest "$d/DashBoard_Main.kzb")" &&
           test "$(digest "$d/ias-shell.so")" = a69cc243e673ecc9443e68db295c15a9e2822ae91f4efa815430ae6ae9513e90 &&
           test "$(digest "$d/vmdisplay-wayland")" = 1ef3005c1160f6b13cf1fbccaa62e01b86f9b1cd90c17dddec207c7ab4a61538; then
            rm -rf "$d"; removed=$((removed + 1))
        elif test -n "$reference" && test "$(cat "$d/SHA256SUMS")" = "$(cat "$reference/SHA256SUMS")"; then
            rm -rf "$d"; removed=$((removed + 1))
        else reference=$d; fi
    done
    for d in "$base"/kzb-*; do
        test -d "$d" && test ! -L "$d" && test -s "$d/DashBoard_Main.kzb" &&
          test ! -L "$d/DashBoard_Main.kzb" && test -f "$d/SHA256SUMS" && test ! -L "$d/SHA256SUMS" || continue
        snapshot_contents_only "$d" || continue
        actual=$(cd "$d" && sha256sum DashBoard_Main.kzb) || continue
        test "$actual" = "$(cat "$d/SHA256SUMS")" || continue
        modified_kzb "$(digest "$d/DashBoard_Main.kzb")" || continue
        rm -rf "$d"; removed=$((removed + 1))
    done
    echo "已清理旧版重复或已知修改档快照：$removed 份；原始、未知及手动档案保留"
}
snapshot_contents_only() {
    for f in "$1"/* "$1"/.[!.]* "$1"/..?*; do
        test -e "$f" || test -L "$f" || continue
        case "${f##*/}" in
            ias-shell.so|DashBoard_Main.kzb|vmdisplay-wayland|wayland_vm.service|SHA256SUMS)
                test -f "$f" && test ! -L "$f" || return 1;;
            *) return 1;;
        esac
    done
}
storage_report() {
    probe=/root
    used=0
    if test -d "$base"; then
        probe=$base
        used=$(du -sk "$base" | awk '{print $1}')
    fi
    avail=$(df -Pk "$probe" | awk 'END {print $4}')
    case "$used:$avail" in *[!0-9:]*|:*|*:) echo '空间统计暂不可用';;
        *) echo "备份目录剩余占用：$used KB；所在文件系统可用：$avail KB";;
    esac
}
backup_once() {
    test "$(status)" = ASK || fail '首次备份选择已保存，不会再次备份或覆盖'
    # User confirmation allows a custom original; reject profiles we know we already modified.
    if modified_kzb "$(digest "$kzb")" || test "$(digest "$ias")" = a69cc243e673ecc9443e68db295c15a9e2822ae91f4efa815430ae6ae9513e90; then
        fail '当前已是修改档，不能保存为用户初始文件；请选择不备份'
    fi
    expected=$(live_manifest) || fail '当前四文件不完整，不能保存初始档案'
    bytes=0
    for n in $names; do p=$(live_path "$n"); size=$(wc -c < "$p"); bytes=$((bytes + size)); done
    space /root "$bytes"
    mkdir -p "$base"
    test ! -L "$base/original.new" || fail '初始备份临时路径异常'
    rm -rf "$base/original.new"
    mkdir "$base/original.new"
    new_original=yes
    for n in $names; do p=$(live_path "$n"); cp -p "$p" "$base/original.new/$n"; done
    printf '%s\n' "$expected" > "$base/original.new/SHA256SUMS"
    valid_four "$base/original.new" || fail '初始档案校验失败，尚未刷入'
    test "$expected" = "$(live_manifest)" || fail '备份期间当前文件发生变化，尚未刷入'
    test ! -e "$original" && test ! -L "$original" || fail '用户初始档案已存在，禁止覆盖'
    mv "$base/original.new" "$original"
    new_original=no
    sync
    echo '用户初始四文件已保存，今后不再备份或覆盖'
}
apply_four() {
    src=$1
    valid_four "$src" || fail '还原或安装源文件不完整，尚未替换'
    pinned=$(cat "$src/SHA256SUMS")
    bytes=0
    for n in $names; do size=$(wc -c < "$src/$n"); bytes=$((bytes + size)); done
    staging=yes
    for n in $names; do p=$(live_path "$n"); rm -f "$p.hs5-new"; done
    for n in $names; do p=$(live_path "$n"); space "${p%/*}" "$bytes"; done
    # Stage every changed file before the first rename. Source backup remains untouched.
    for n in $names; do
        p=$(live_path "$n")
        rm -f "$p.hs5-new"
        if test -f "$p" && test ! -L "$p" && test "$(digest "$p")" = "$(digest "$src/$n")"; then continue; fi
        expected=$(digest "$src/$n") || fail '读取源文件失败，正式文件未改动'
        cp -p "$src/$n" "$p.hs5-new"
        actual=$(digest "$p.hs5-new") || fail '读取待替换文件失败，正式文件未改动'
        test "$actual" = "$expected" || fail '待替换文件校验失败，正式文件未改动'
    done
    valid_four "$src" || fail '源文件在准备期间发生变化，正式文件未改动'
    test "$pinned" = "$(cat "$src/SHA256SUMS")" || fail '源文件在准备期间发生变化，正式文件未改动'
    for n in $names; do p=$(live_path "$n"); if test -f "$p.hs5-new"; then mv -f "$p.hs5-new" "$p"; fi; done
    test "$(live_manifest)" = "$(cat "$src/SHA256SUMS")" || fail '替换后校验失败，请还原原车默认'
    sync
}

case "${1:-}" in
    status) check_base; status; exit 0;;
esac
check_base
take_lock
case "${1:-}" in
    maintain) legacy_cleanup;;
    maintain-report) legacy_cleanup; storage_report;;
    backup) backup_once;;
    skip)
        test "$(status)" = ASK || fail '首次备份选择已保存，不会再次修改'
        mkdir -p "$base"
        printf 'SKIP\n' > "$base/original-choice.new"
        mv -f "$base/original-choice.new" "$base/original-choice"
        sync
        echo '已跳过初始备份；还原时使用 App 内置原厂四文件';;
    prepare-input)
        test ! -L "$input" || fail '传输临时路径异常'
        rm -rf "$input"; mkdir "$input"
        for n in $names; do p=$(live_path "$n"); rm -f "$p.hs5-new"; done
        # Both upload storage and all target filesystems must have staging headroom.
        for p in /tmp "${ias%/*}" "${kzb%/*}" "${vm%/*}" "${service%/*}"; do space "$p" "$2"; done;;
    seal-input)
        chmod 755 "$input/ias-shell.so" "$input/DashBoard_Main.kzb" "$input/vmdisplay-wayland"
        chmod 644 "$input/wayland_vm.service"
        (cd "$input" && sha256sum $names > SHA256SUMS)
        valid_four "$input" || fail '传输文件校验失败';;
    apply-original) apply_four "$original";;
    apply-input) apply_four "$input";;
    clean-input)
        test ! -L "$input" || fail '传输临时路径异常'
        rm -rf "$input"
        for n in $names; do p=$(live_path "$n"); rm -f "$p.hs5-new"; done
        rm -f /tmp/ias-shell.hs5-app.so /tmp/DashBoard_Main.hs5-app.kzb /tmp/DashBoard_Main.hs5-style.kzb /tmp/vmdisplay-wayland.hs5-app /tmp/wayland_vm.factory.hs5-app.service /tmp/wayland_vm.hs5-app.service;;
    *) fail '不支持的仪表文件操作';;
esac
