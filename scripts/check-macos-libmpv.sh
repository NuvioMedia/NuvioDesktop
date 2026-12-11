#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
runtime_dir="$(cd "$1" && pwd)"
temp_dir="$(mktemp -d)"
trap 'rm -rf "$temp_dir"' EXIT

xcrun clang -I "$repo_root/composeApp/src/desktopMain/native/macos/include" \
  -Wl,-rpath,"$runtime_dir" -o "$temp_dir/check" -x c - <<'C'
#include <dlfcn.h>
#include <mpv/client.h>
#include <stdio.h>

int main(int argc, char **argv) {
    void *library = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!library) {
        fprintf(stderr, "%s\n", dlerror());
        return 1;
    }

    mpv_handle *(*create)(void) = dlsym(library, "mpv_create");
    int (*initialize)(mpv_handle *) = dlsym(library, "mpv_initialize");
    void (*destroy)(mpv_handle *) = dlsym(library, "mpv_terminate_destroy");
    if (!create || !initialize || !destroy) {
        fputs("Bundled libmpv is missing its client API\n", stderr);
        return 1;
    }

    mpv_handle *player = create();
    if (!player) {
        fputs("Bundled libmpv could not create a player\n", stderr);
        return 1;
    }
    int result = initialize(player);
    destroy(player);
    if (result < 0) {
        fprintf(stderr, "Bundled libmpv initialization failed (%d)\n", result);
        return 1;
    }
    puts("Bundled libmpv loaded and initialized");
    return 0;
}
C

env -u DYLD_LIBRARY_PATH -u DYLD_FALLBACK_LIBRARY_PATH \
  "$temp_dir/check" "$runtime_dir/libmpv.2.dylib"
