#!/usr/bin/env bash
# CPU-only tests. No ECU image, transport, target address or board support package.
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
printf 'Simulator artifacts: %s\n' "$out"
for cpu in m2 m2e; do
    arch="sh${cpu#m}"
    flags=(-mb "-$cpu" -std=c99 -ffreestanding -fno-builtin -O2 -Wall -Wextra -Werror)
    sh-elf-gcc "${flags[@]}" -fstack-usage -c ri.c -o "$out/ri-$cpu.o"
    sh-elf-size -A "$out/ri-$cpu.o"
    test -z "$(sh-elf-nm -u "$out/ri-$cpu.o")"
    sh-elf-gcc -mb "-$cpu" -c tests/simulator-entry.S -o "$out/entry-$cpu.o"
    for test in normal sentinel; do
        extra=()
        expected=0
        if [ "$test" = sentinel ]; then
            extra=(-DFAIL_CONTROL -Wno-unused-function)
            expected=43
        fi
        sh-elf-gcc "${flags[@]}" "${extra[@]}" -I. -c tests/simulator-test.c -o "$out/test-$cpu-$test.o"
        sh-elf-ld -EB -e sim_entry -o "$out/sim-$cpu-$test.elf" "$out/entry-$cpu.o" "$out/test-$cpu-$test.o" "$out/ri-$cpu.o"
        result=0
        timeout 10s sh-elf-run -E big --architecture="$arch" "$out/sim-$cpu-$test.elf" || result=$?
        echo "$arch $test status=$result expected=$expected"
        test "$result" = "$expected"
    done
    # Newlib is used only for test output, never by the scheduler.
    sh-elf-gcc -mb "-$cpu" -std=c99 -O2 -Wall -Wextra -Werror -I. test_ri.c "$out/ri-$cpu.o" -o "$out/unit-$cpu.elf"
    timeout 60s sh-elf-run -E big --architecture="$arch" "$out/unit-$cpu.elf"
done
