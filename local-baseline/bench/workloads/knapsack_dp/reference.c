int read(void);
int write(int);

int knapsack(int weights[256], int values[256], int n, int capacity, int dp[2049]) {
    int c = 0;
    int i = 0;
    int candidate = 0;
    c = 0;
    while (c <= capacity) {
        dp[c] = 0;
        c = c + 1;
    }
    i = 0;
    while (i < n) {
        c = capacity;
        while (c >= weights[i]) {
            candidate = dp[c - weights[i]] + values[i];
            if (candidate > dp[c]) {
                dp[c] = candidate;
            }
            c = c - 1;
        }
        i = i + 1;
    }
    return dp[capacity];
}

int main0(void) {
    int n = read();
    int capacity = read();
    int state = read();
    int weights[256];
    int values[256];
    int dp[2049];
    int i = 0;
    int best = 0;
    int checksum = 0;
    if (n < 1) {
        write(0);
        write(0);
        return 0;
    }
    if (n > 256) {
        n = 256;
    }
    if (capacity < 0) {
        capacity = 0;
    }
    if (capacity > 2048) {
        capacity = 2048;
    }
    while (i < n) {
        state = (state * 75 + 74) % 65521;
        weights[i] = state % 32 + 1;
        state = (state * 75 + 74) % 65521;
        values[i] = state % 100 + 1;
        i = i + 1;
    }
    best = knapsack(weights, values, n, capacity, dp);
    i = 0;
    while (i <= capacity) {
        checksum = (checksum * 31 + dp[i]) % 1000003;
        i = i + 1;
    }
    write(best);
    write(checksum);
    return 0;
}
