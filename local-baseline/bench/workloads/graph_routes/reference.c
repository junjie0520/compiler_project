int read(void);
int write(int);

int dijkstra(int w[64][64], int n, int source, int dist[64]) {
    int used[64];
    int i = 0;
    int j = 0;
    int u = 0;
    int v = 0;
    int best = 0;
    int nd = 0;
    int total = 0;
    while (i < n) {
        dist[i] = 1000000;
        used[i] = 0;
        i = i + 1;
    }
    dist[source] = 0;
    i = 0;
    while (i < n) {
        u = -1;
        best = 1000000;
        j = 0;
        while (j < n) {
            if (used[j] == 0 && dist[j] < best) {
                best = dist[j];
                u = j;
            }
            j = j + 1;
        }
        if (u < 0) {
            i = n;
        } else {
            used[u] = 1;
            v = 0;
            while (v < n) {
                if (used[v] == 0 && w[u][v] < 1000000) {
                    nd = dist[u] + w[u][v];
                    if (nd < dist[v]) {
                        dist[v] = nd;
                    }
                }
                v = v + 1;
            }
            i = i + 1;
        }
    }
    i = 0;
    while (i < n) {
        total = total + dist[i];
        i = i + 1;
    }
    return total;
}

int main0(void) {
    int n = read();
    int sources = read();
    int state = read();
    int w[64][64];
    int dist[64];
    int i = 0;
    int j = 0;
    int s = 0;
    int src = 0;
    int total = 0;
    int checksum = 0;
    if (n < 1) {
        write(0);
        write(0);
        return 0;
    }
    if (n > 64) {
        n = 64;
    }
    while (i < n) {
        j = 0;
        while (j < n) {
            if (i == j) {
                w[i][j] = 0;
            } else {
                state = (state * 75 + 74) % 65521;
                if (state % 5 == 0) {
                    w[i][j] = 1000000;
                } else {
                    w[i][j] = state % 900 + 1;
                }
            }
            j = j + 1;
        }
        i = i + 1;
    }
    while (s < sources) {
        src = (s * 97 + state) % n;
        total = total + dijkstra(w, n, src, dist);
        i = 0;
        while (i < n) {
            checksum = (checksum + (dist[i] % 1000) * (i + 1)) % 1000003;
            i = i + 1;
        }
        s = s + 1;
    }
    write(total);
    write(checksum);
    return 0;
}
