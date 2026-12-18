int read(void);
int write(int);

int main0(void) {
    int n = read();
    int m = read();
    int queries = read();
    int alphabet = read();
    int seed = read();
    int text[65536];
    int pattern[512];
    int prefix[512];
    int state = seed;
    int i = 0;
    int j = 0;
    int q = 0;
    int start = 0;
    int matches = 0;
    int checksum = 0;
    if (m == 0 || m > n) {
        write(0);
        write(0);
        return 0;
    }
    while (i < n) {
        state = (state * 75 + 74) % 65521;
        text[i] = state % alphabet;
        i = i + 1;
    }
    while (q < queries) {
        start = (q * 997 + seed) % (n - m + 1);
        i = 0;
        while (i < m) {
            pattern[i] = text[start + i];
            i = i + 1;
        }
        prefix[0] = 0;
        i = 1;
        j = 0;
        while (i < m) {
            while (j > 0 && pattern[i] != pattern[j]) {
                j = prefix[j - 1];
            }
            if (pattern[i] == pattern[j]) {
                j = j + 1;
            }
            prefix[i] = j;
            i = i + 1;
        }
        i = 0;
        j = 0;
        while (i < n) {
            while (j > 0 && text[i] != pattern[j]) {
                j = prefix[j - 1];
            }
            if (text[i] == pattern[j]) {
                j = j + 1;
            }
            if (j == m) {
                matches = matches + 1;
                checksum = (checksum + i - m + 1 + q) % 1000003;
                j = prefix[j - 1];
            }
            i = i + 1;
        }
        q = q + 1;
    }
    write(matches);
    write(checksum);
    return 0;
}
