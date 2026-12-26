// Offline adapter for generate.py. Input is a series of public test seeds,
// each followed by the legacy signature to verify against the derived key.
#include <stdio.h>
#include <string.h>
#include "sr25519lib/sr25519.h"

static void hex(const uint8_t *bytes, size_t count, int separator) {
    for (size_t i = 0; i < count; ++i) {
        printf("%02x", (unsigned int)bytes[i]);
    }
    putchar(separator);
}

int main(int argc, char **argv) {
    if (argc != 2) return 1;
    const uint8_t *message = (const uint8_t *)argv[1];
    const size_t length = strlen(argv[1]);
    uint8_t seed[SR25519_SEED_SIZE], archived[SR25519_SIGNATURE_SIZE];
    uint8_t pair[SR25519_KEYPAIR_SIZE], expanded[SR25519_SECRET_SIZE];
    uint8_t signature[SR25519_SIGNATURE_SIZE];
    const uint8_t *public_key = pair + SR25519_SECRET_SIZE;

    for (;;) {
        size_t count = fread(seed, 1, sizeof seed, stdin);
        if (count == 0 && feof(stdin) && !ferror(stdin)) break;
        if (count != sizeof seed || fread(archived, 1, sizeof archived, stdin) != sizeof archived) {
            fputs("Incomplete historical fixture\n", stderr);
            return 1;
        }
        sr25519_keypair_from_seed(pair, seed);
        sr25519_to_ed25519_bytes(expanded, pair);
        if (!sr25519_verify(archived, message, length, public_key)) {
            fputs("Historical signature verification failed\n", stderr);
            return 1;
        }
        sr25519_sign(signature, public_key, pair, message, length);
        if (!sr25519_verify(signature, message, length, public_key)) {
            fputs("Generated signature verification failed\n", stderr);
            return 1;
        }
        hex(seed, sizeof seed, ' ');
        hex(pair, 32, ' ');
        hex(pair + 32, 32, ' ');
        hex(public_key, SR25519_PUBLIC_SIZE, ' ');
        hex(expanded, sizeof expanded, ' ');
        hex(signature, sizeof signature, '\n');
    }
    return ferror(stdout) || fflush(stdout) != 0;
}
