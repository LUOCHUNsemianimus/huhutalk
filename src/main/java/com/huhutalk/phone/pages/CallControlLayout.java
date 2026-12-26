package com.huhutalk.phone.pages;

/** Content-local bounds shared by painting and pointer dispatch. */
record CallControlLayout(int width, int height, int count, int columns, int row, int top, boolean round) {
    static CallControlLayout of(int width, int height, int count, int preferred, boolean round) {
        return of(width, height, count, preferred, round, 0);
    }

    static CallControlLayout forPicker(int width, int height, int count, int preferred, int memberRow,
                                       boolean round) {
        int header = pickerHeader(height, preferred, memberRow);
        return of(width, height, count, preferred, round, header + memberRow);
    }

    static int pickerHeader(int height, int preferred, int memberRow) {
        return Math.min(preferred, Math.max(0, height - memberRow) / 2);
    }

    private static CallControlLayout of(int width, int height, int count, int preferred, boolean round,
                                        int reserved) {
        int columns = Math.max(1, Math.min(count, round ? Math.max(2, width / 24) : 2));
        int rows = (count + columns - 1) / columns;
        int budget = Math.max(0, Math.min(height * 2 / 3 - 2, height - reserved));
        int row = rows == 0 ? 0 : Math.min(preferred, budget / rows);
        return new CallControlLayout(width, height, count, columns, row, height - rows * row, round);
    }

    record PickerMember(int pad, int iconSize, int nameWidth) {}

    static PickerMember pickerMember(int width, int height) {
        int pad = Math.min(2, Math.max(1, width / 12));
        int iconSize = Math.max(0, Math.min(16, Math.min(height - 4 * pad, (width - 6 * pad) / 3)));
        return new PickerMember(pad, iconSize, Math.max(0, width - 6 * pad - 2 * iconSize));
    }

    static float pickerNameScale(float preferred, int textWidth, int available) {
        float minimum = Math.min(preferred, 0.85f);
        return Math.max(minimum, Math.min(preferred, available / (float) Math.max(1, textWidth)));
    }

    static float fitCaption(float preferred, int textWidth, int available) {
        return Math.min(preferred, Math.max(0, available) / (float) Math.max(1, textWidth));
    }

    int identityRow(int preferred) {
        return Math.min(preferred, top / 3);
    }

    record Bounds(int x, int y, int width, int height) {
        boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
        }
    }

    Bounds button(int index) {
        int column = index % columns;
        int first = index - column;
        int slots = Math.min(columns, count - first);
        int y = top + index / columns * row;
        if (round) {
            int size = Math.max(0, Math.min(row, width / columns) - 4);
            int gap = 4;
            int left = (width - slots * size - (slots - 1) * gap) / 2;
            return new Bounds(left + column * (size + gap), y + (row - size) / 2, size, size);
        }
        int left = column * width / columns;
        int right = (column + 1) * width / columns;
        return new Bounds(left + 2, y + 2, Math.max(0, right - left - 4), Math.max(0, row - 4));
    }

    int hit(double x, double y) {
        for (int index = 0; index < count; index++) {
            Bounds bounds = button(index);
            if (!bounds.contains(x, y)) continue;
            if (!round) return index;
            if (bounds.width() < 5) continue;
            int radius = bounds.width() / 2;
            double cornerX = Math.max(0, radius - Math.min(x - bounds.x(), bounds.x() + bounds.width() - x));
            double cornerY = Math.max(0, radius - Math.min(y - bounds.y(), bounds.y() + bounds.height() - y));
            if (cornerX * cornerX + cornerY * cornerY <= radius * radius) return index;
        }
        return -1;
    }
}
