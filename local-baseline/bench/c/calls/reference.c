int read(void);
int write(int);
int step(int x);
int transform(int x);
int descend(int n, int acc);

int main0(void) {
    int n = read();
    int depth = read();
    int i = 0;
    int sum = 0;
    while (i < n) {
        sum = sum + step(i % 1024);
        i = i + 1;
    }
    write(sum + descend(depth, 0));
    return 0;
}

int step(int x) {
    return transform(x) + transform(x + 1);
}

int transform(int x) {
    return (x * 3 + 7) % 97;
}

int descend(int n, int acc) {
    if (n <= 0) {
        return acc;
    }
    return descend(n - 1, acc + step(n));
}
