int read(void);
int write(int);

int sift_down(int a[65536], int root, int size) {
    int child = root * 2 + 1;
    int tmp = 0;
    while (child < size) {
        if (child + 1 < size && a[child] < a[child + 1]) {
            child = child + 1;
        }
        if (a[root] >= a[child]) {
            return 0;
        }
        tmp = a[root];
        a[root] = a[child];
        a[child] = tmp;
        root = child;
        child = root * 2 + 1;
    }
    return 0;
}

int main0(void) {
    int n = read();
    int state = read();
    int a[65536];
    int i = 0;
    int tmp = 0;
    int sorted = 1;
    int hash = 0;
    while (i < n) {
        state = (state * 75 + 74) % 65521;
        a[i] = state % 8191 - 4095;
        i = i + 1;
    }
    i = n / 2;
    while (i > 0) {
        i = i - 1;
        sift_down(a, i, n);
    }
    i = n - 1;
    while (i > 0) {
        tmp = a[0];
        a[0] = a[i];
        a[i] = tmp;
        sift_down(a, 0, i);
        i = i - 1;
    }
    i = 0;
    while (i < n) {
        if (i > 0 && a[i] < a[i - 1]) {
            sorted = 0;
        }
        hash = (hash * 31 + a[i] + 4095) % 1000003;
        i = i + 1;
    }
    write(sorted);
    if (n > 0) {
        write(a[n / 2]);
    } else {
        write(0);
    }
    write(hash);
    return 0;
}
