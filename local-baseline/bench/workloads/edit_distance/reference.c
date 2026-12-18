int read(void);
int write(int);

int min3(int a, int b, int c) {
    if (b < a) {
        a = b;
    }
    if (c < a) {
        a = c;
    }
    return a;
}

int main0(void) {
    int n = read();
    int m = read();
    int pairs = read();
    int state = read();
    int a[256];
    int b[256];
    int distance[257][257];
    int p = 0;
    int i = 0;
    int j = 0;
    int cost = 0;
    int last = 0;
    int total = 0;
    while (p < pairs) {
        i = 0;
        while (i < n) {
            state = (state * 75 + 74) % 65521;
            a[i] = state % 23;
            i = i + 1;
        }
        j = 0;
        while (j < m) {
            state = (state * 75 + 74) % 65521;
            b[j] = state % 23;
            j = j + 1;
        }
        i = 0;
        while (i <= n) {
            distance[i][0] = i;
            i = i + 1;
        }
        j = 0;
        while (j <= m) {
            distance[0][j] = j;
            j = j + 1;
        }
        i = 1;
        while (i <= n) {
            j = 1;
            while (j <= m) {
                cost = a[i - 1] != b[j - 1];
                distance[i][j] = min3(distance[i - 1][j] + 1,
                                      distance[i][j - 1] + 1,
                                      distance[i - 1][j - 1] + cost);
                j = j + 1;
            }
            i = i + 1;
        }
        last = distance[n][m];
        total = total + last;
        p = p + 1;
    }
    write(total);
    write(last);
    return 0;
}
