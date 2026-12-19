int read(void);
int write(int);

int board_size;
int columns[32];
int diagonal1[64];
int diagonal2[64];
int solutions;

int search(int row) {
    int col = 0;
    if (row == board_size) {
        solutions = solutions + 1;
        return 0;
    }
    while (col < board_size) {
        if (columns[col] == 0 && diagonal1[row + col] == 0 && diagonal2[row - col + board_size] == 0) {
            columns[col] = 1;
            diagonal1[row + col] = 1;
            diagonal2[row - col + board_size] = 1;
            search(row + 1);
            columns[col] = 0;
            diagonal1[row + col] = 0;
            diagonal2[row - col + board_size] = 0;
        }
        col = col + 1;
    }
    return 0;
}

int main0(void) {
    int boards = read();
    int b = 0;
    int i = 0;
    int board = 0;
    int total = 0;
    int checksum = 0;
    while (b < boards) {
        board = read();
        if (board < 0) {
            board = 0;
        }
        if (board > 12) {
            board = 12;
        }
        i = 0;
        while (i < 32) {
            columns[i] = 0;
            i = i + 1;
        }
        i = 0;
        while (i < 64) {
            diagonal1[i] = 0;
            diagonal2[i] = 0;
            i = i + 1;
        }
        board_size = board;
        solutions = 0;
        search(0);
        total = total + solutions;
        checksum = (checksum * 131 + solutions + board * 17) % 1000003;
        write(solutions);
        b = b + 1;
    }
    write(total);
    write(checksum);
    return 0;
}
