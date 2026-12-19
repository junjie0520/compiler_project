int read(void);
int write(int);

int hash_checksum;

int build_tables(int text[32768], int hash[32769], int power[32769], int n) {
    int i = 0;
    power[0] = 1;
    hash[0] = 0;
    while (i < n) {
        power[i + 1] = (power[i] * 31) % 40961;
        hash[i + 1] = (hash[i] * 31 + text[i]) % 40961;
        i = i + 1;
    }
    return 0;
}

int count_matches(int text[32768], int hash[32769], int power[32769],
                  int n, int m, int start, int q) {
    int pos = 0;
    int j = 0;
    int other = 0;
    int pattern_hash = 0;
    int same = 0;
    int matches = 0;
    pattern_hash = (hash[start + m] - hash[start] * power[m] % 40961 + 40961) % 40961;
    while (pos + m <= n) {
        other = (hash[pos + m] - hash[pos] * power[m] % 40961 + 40961) % 40961;
        if (other == pattern_hash) {
            same = 1;
            j = 0;
            while (j < m) {
                if (text[pos + j] != text[start + j]) {
                    same = 0;
                }
                j = j + 1;
            }
            if (same == 1) {
                matches = matches + 1;
                hash_checksum = (hash_checksum + pos + q) % 1000003;
            }
        }
        pos = pos + 1;
    }
    return matches;
}

int main0(void) {
    int n = read();
    int m = read();
    int queries = read();
    int state = read();
    int seed = state;
    int text[32768];
    int hash[32769];
    int power[32769];
    int i = 0;
    int q = 0;
    int start = 0;
    int total = 0;
    hash_checksum = 0;
    if (n < 0) {
        n = 0;
    }
    if (n > 32768) {
        n = 32768;
    }
    if (m < 1 || m > n) {
        write(0);
        write(0);
        return 0;
    }
    while (i < n) {
        state = (state * 75 + 74) % 65521;
        text[i] = state % 26 + 1;
        i = i + 1;
    }
    build_tables(text, hash, power, n);
    while (q < queries) {
        start = (q * 997 + seed) % (n - m + 1);
        total = total + count_matches(text, hash, power, n, m, start, q);
        q = q + 1;
    }
    write(total);
    write(hash_checksum);
    return 0;
}
