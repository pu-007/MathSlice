import os
import zlib

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FIXTURES = os.path.join(ROOT, "tests", "fixtures")
FONT = "/usr/share/fonts/liberation/LiberationSans-Regular.ttf"


def page_image(index: int, width=1000, height=1414) -> Image.Image:
    image = Image.new("RGB", (width, height), "white")
    draw = ImageDraw.Draw(image)
    font = ImageFont.truetype(FONT, 34)
    small = ImageFont.truetype(FONT, 24)
    draw.text((60, 50), f"MathSlice PDF fixture page {index}", fill="black", font=font)
    for row in range(6):
        y = 190 + row * 180
        draw.text((60, y), f"{row + 1}. question {index}-{row + 1}", fill="black", font=font)
        for line in range(3):
            draw.text((90, y + 48 + line * 32), "x^2 + 2x + 1 = (x + 1)^2", fill=(70, 70, 70), font=small)
        draw.line((60, y + 160, width - 60, y + 160), fill=(200, 200, 200), width=2)
    return image


def write_pdf(path: str, images) -> None:
    """Minimal image-only PDF; avoids a PyMuPDF dependency for a tiny fixture."""
    objects = []

    def add(body: bytes) -> int:
        objects.append(body)
        return len(objects)

    page_ids, content_ids, image_ids = [], [], []
    for image in images:
        w, h = image.size
        rgb = image.tobytes()
        compressed = zlib.compress(rgb, 9)
        image_id = add(
            b"<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceRGB "
            b"/BitsPerComponent 8 /Filter /FlateDecode /Length %d >>\nstream\n" % (w, h, len(compressed))
            + compressed + b"\nendstream"
        )
        image_ids.append(image_id)
        content = b"q %d 0 0 %d 0 0 cm /Im0 Do Q" % (w, h)
        content_id = add(b"<< /Length %d >>\nstream\n" % len(content) + content + b"\nendstream")
        content_ids.append(content_id)
        page_ids.append(add(
            b"<< /Type /Page /Parent 0 0 R /MediaBox [0 0 %d %d] "
            b"/Resources << /XObject << /Im0 %d 0 R >> >> /Contents %d 0 R >>" % (w, h, image_id, content_id)
        ))

    pages_id = add(b"")  # placeholder, patched below
    kids = b" ".join(b"%d 0 R" % pid for pid in page_ids)
    objects[pages_id - 1] = b"<< /Type /Pages /Count %d /Kids [%s] >>" % (len(page_ids), kids)
    for pid in page_ids:
        objects[pid - 1] = objects[pid - 1].replace(b"/Parent 0 0 R", b"/Parent %d 0 R" % pages_id)
    catalog_id = add(b"<< /Type /Catalog /Pages %d 0 R >>" % pages_id)

    out = bytearray(b"%PDF-1.4\n")
    offsets = [0]
    for index, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += b"%d 0 obj\n" % index + body + b"\nendobj\n"
    xref = len(out)
    out += b"xref\n0 %d\n" % (len(objects) + 1)
    out += b"0000000000 65535 f \n"
    for offset in offsets[1:]:
        out += b"%010d 00000 n \n" % offset
    out += b"trailer\n<< /Size %d /Root %d 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objects) + 1, catalog_id, xref)
    with open(path, "wb") as handle:
        handle.write(out)


def main() -> None:
    os.makedirs(FIXTURES, exist_ok=True)
    images = [page_image(i) for i in (1, 2, 3)]
    path = os.path.join(FIXTURES, "pdf-3pages.pdf")
    write_pdf(path, images)
    print("wrote", path, os.path.getsize(path), "bytes")


if __name__ == "__main__":
    main()
