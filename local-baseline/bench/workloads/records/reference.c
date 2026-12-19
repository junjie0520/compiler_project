int read(void);
int write(int);

struct Entry {
    int price;
    int quantity;
    int notes[3];
};

struct Entry saved;
int audit_count;
int scale;

int bump(void) {
    audit_count = audit_count + 1;
    return 1;
}

int compute_total(struct Entry items[64], int n) {
    int i = 0;
    int total = 0;
    while (i < n) {
        total = total + items[i].price * items[i].quantity;
        i = i + 1;
    }
    return total;
}

int entry_score(struct Entry e) {
    e.price = e.price + 1;
    return e.price * e.quantity + e.notes[0];
}

int main0(void) {
    int n = read();
    int state = read();
    struct Entry entries[64];
    int i = 0;
    int total = 0;
    int score_sum = 0;
    int scaled = 0;
    int checksum = 0;
    if (n < 0) {
        n = 0;
    }
    if (n > 64) {
        n = 64;
    }
    while (i < n) {
        state = (state * 75 + 74) % 65521;
        entries[i].price = state % 200 + 1;
        state = (state * 75 + 74) % 65521;
        entries[i].quantity = state % 20 + 1;
        state = (state * 75 + 74) % 65521;
        entries[i].notes[0] = state % 100;
        state = (state * 75 + 74) % 65521;
        entries[i].notes[1] = state % 100;
        entries[i].notes[2] = entries[i].price + entries[i].quantity;
        i = i + 1;
    }
    total = compute_total(entries, n);
    i = 0;
    while (i < n) {
        score_sum = (score_sum + entry_score(entries[i])) % 1000003;
        i = i + 1;
    }
    {
        int total = 5;
        i = 0;
        while (i < n) {
            if (entries[i].price > 100 && bump()) {
                checksum = (checksum + entries[i].notes[i % 3]) % 1000003;
            }
            if (entries[i].quantity > 18 || bump()) {
                checksum = (checksum + entries[i].price) % 1000003;
            }
            i = i + 1;
        }
        write(total);
    }
    if (n > 0) {
        scaled = (scale = total / n) * 2;
        scaled = scaled + scale % 7;
    } else {
        scaled = 0;
    }
    saved.price = total;
    saved.quantity = n;
    saved.notes[0] = scale;
    saved.notes[1] = audit_count;
    saved.notes[2] = saved.price % 1000;
    write(total);
    write(score_sum);
    write(scaled);
    write(scale);
    write(checksum);
    write(audit_count);
    write(saved.price);
    write(saved.quantity);
    write(saved.notes[0]);
    write(saved.notes[1]);
    write(saved.notes[2]);
    return 0;
}
