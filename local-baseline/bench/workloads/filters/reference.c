int read(void);
int write(int);

int signal[32768];

int smooth(int source[32768], int dest[32768], int n) {
    int i = 0;
    int left = 0;
    int center = 0;
    int right = 0;
    while (i < n) {
        left = source[i];
        center = source[i];
        right = source[i];
        if (i > 0) {
            left = source[i - 1];
        }
        if (i + 1 < n) {
            right = source[i + 1];
        }
        dest[i] = (left + center * 2 + right) / 4;
        i = i + 1;
    }
    return 0;
}

int combine(int a[32768], int b[32768], int n) {
    int i = 0;
    int total = 0;
    while (i < n) {
        a[i] = a[i] + b[i];
        total = total + a[i];
        i = i + 1;
    }
    return total;
}

int main0(void) {
    int n = read();
    int state = read();
    int filtered[32768];
    int i = 0;
    int total = 0;
    int checksum = 0;
    if (n < 0) {
        n = 0;
    }
    if (n > 32768) {
        n = 32768;
    }
    while (i < n) {
        state = (state * 75 + 74) % 65521;
        signal[i] = state % 2001 - 1000;
        i = i + 1;
    }
    smooth(signal, filtered, n);
    smooth(filtered, filtered, n);
    total = combine(filtered, filtered, n);
    total = total + combine(filtered, signal, n);
    i = 0;
    while (i < n) {
        checksum = (checksum * 31 + filtered[i]) % 1000003;
        i = i + 1;
    }
    if (n > 0) {
        write(filtered[n / 2]);
    } else {
        write(0);
    }
    write(total);
    write(checksum);
    return 0;
}
