int read(void);
int write(int);

int partition(int a[16384], int left, int right) {
    int pivot = a[(left + right) / 2];
    int i = left;
    int j = right;
    int tmp = 0;
    while (i <= j) {
        while (a[i] < pivot) {
            i = i + 1;
        }
        while (a[j] > pivot) {
            j = j - 1;
        }
        if (i <= j) {
            tmp = a[i];
            a[i] = a[j];
            a[j] = tmp;
            i = i + 1;
            j = j - 1;
        }
    }
    return i;
}

int quick_sort(int a[16384], int left, int right) {
    int split = 0;
    if (left >= right) {
        return 0;
    }
    split = partition(a, left, right);
    quick_sort(a, left, split - 1);
    quick_sort(a, split, right);
    return 0;
}

int lower_bound(int a[16384], int n, int target) {
    int lo = 0;
    int hi = n;
    int mid = 0;
    while (lo < hi) {
        mid = (lo + hi) / 2;
        if (a[mid] < target) {
            lo = mid + 1;
        } else {
            hi = mid;
        }
    }
    return lo;
}

int upper_bound(int a[16384], int n, int target) {
    int lo = 0;
    int hi = n;
    int mid = 0;
    while (lo < hi) {
        mid = (lo + hi) / 2;
        if (a[mid] <= target) {
            lo = mid + 1;
        } else {
            hi = mid;
        }
    }
    return lo;
}

int main0(void) {
    int n = read();
    int queries = read();
    int state = read();
    int a[16384];
    int i = 0;
    int q = 0;
    int target = 0;
    int lo = 0;
    int hi = 0;
    int sorted = 1;
    int unsorted = 0;
    int total = 0;
    int mean = 0;
    int checksum = 0;
    int found = 0;
    if (n < 0) {
        n = 0;
    }
    if (n > 16384) {
        n = 16384;
    }
    while (i < n) {
        state = (state * 75 + 74) % 65521;
        a[i] = state % 2001 - 1000;
        i = i + 1;
    }
    quick_sort(a, 0, n - 1);
    i = 0;
    while (i < n) {
        if (i > 0 && a[i] < a[i - 1]) {
            sorted = 0;
        }
        total = total + a[i];
        checksum = (checksum * 31 + a[i]) % 1000003;
        i = i + 1;
    }
    if (n > 0) {
        mean = total / n;
    }
    unsorted = !sorted;
    while (q < queries) {
        state = (state * 75 + 74) % 65521;
        target = state % 2001 - 1000;
        if (n > 0 && (target < a[0] || target > a[n - 1])) {
            lo = 0;
            hi = 0;
        } else {
            lo = lower_bound(a, n, target);
            hi = upper_bound(a, n, target);
        }
        found = found + hi - lo;
        q = q + 1;
    }
    if (n > 0) {
        write(a[n / 2]);
    } else {
        write(0);
    }
    write(unsorted);
    write(mean);
    write(checksum);
    write(found);
    return 0;
}
