int read(void);
int write(int);

int touch(int a[32], int b[32], int k) {
    a[k] = a[k] + 1;
    return b[k];
}

int main0(void) {
    int n = read();
    int a[32];
    int b[32];
    int i = 0;
    int k = 0;
    int sum = 0;
    while (i < 32) {
        a[i] = 0;
        b[i] = i % 7;
        i = i + 1;
    }
    i = 0;
    while (i < n) {
        k = i % 32;
        sum = sum + touch(a, a, k) % 31;
        sum = sum + touch(a, b, k);
        i = i + 1;
    }
    write(sum);
    return 0;
}
