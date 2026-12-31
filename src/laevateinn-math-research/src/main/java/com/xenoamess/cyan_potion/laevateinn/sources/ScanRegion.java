package com.xenoamess.cyan_potion.laevateinn.sources;

/** Unverified OCR location on the displayed, cropped PDF page. Coordinates are thousandths from top left. */
public record ScanRegion(int page, int left, int top, int right, int bottom) {
    public ScanRegion {
        if (page < 1 || left < 0 || top < 0 || right > 1000 || bottom > 1000 || left >= right || top >= bottom)
            throw new IllegalArgumentException("Invalid scan position");
    }

    ScanRegion union(ScanRegion other) {
        if (page != other.page) throw new IllegalArgumentException();
        return new ScanRegion(page, Math.min(left, other.left), Math.min(top, other.top),
                Math.max(right, other.right), Math.max(bottom, other.bottom));
    }

    public String position() {
        return "横向 " + left / 10 + "%–" + Math.ceilDiv(right, 10) + "%，纵向 "
                + top / 10 + "%–" + Math.ceilDiv(bottom, 10) + "%";
    }
}
