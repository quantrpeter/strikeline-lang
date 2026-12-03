// PrintOneToTen.sl - prints the numbers 1 to 10 once when the strategy starts

strategy "Print 1 to 10" {
    onInit() {
        for (int i = 1; i <= 10; i += 1) {
            print(i);
        }
    }
}
