"""Vector icons rendered at the screen's pixel ratio."""
from PySide6.QtCore import Qt, QByteArray
from PySide6.QtGui import QIcon, QPixmap, QPainter
from PySide6.QtSvg import QSvgRenderer

MINT = "#61ebc6"
MUTED = "#a7b5c9"
INK = "#10231f"
PINK = "#ff8a8f"
PATHS = {
    "mic": "M9 5a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0z M5 10v1a7 7 0 0 0 14 0v-1 M12 18v4 M9 22h6",
    "stop": "M6 5h12q1 0 1 1v12q0 1-1 1H6q-1 0-1-1V6q0-1 1-1",
    "copy": "M10 8h9q2 0 2 2v9q0 2-2 2h-9q-2 0-2-2v-9q0-2 2-2z M15 5q0-2-2-2H5q-2 0-2 2v8q0 2 2 2",
    "trash": "M4 6h16 M9 6V3h6v3 M6 6l1 15h10l1-15 M10 10v7 M14 10v7",
    "keys": "M3 5h18q1 0 1 1v12q0 1-1 1H3q-1 0-1-1V6q0-1 1-1z M6 9h.1 M10 9h.1 M14 9h.1 M18 9h.1 M6 12h.1 M10 12h.1 M14 12h.1 M18 12h.1 M8 15h8",
    "cursor": "M9 3c1.5 0 3 .5 3 2v14c0 1.5-1.5 2-3 2 M15 3c-1.5 0-3 .5-3 2 M15 21c-1.5 0-3-.5-3-2 M9 12h6",
    "lock": "M6 10h12q2 0 2 2v7q0 2-2 2H6q-2 0-2-2v-7q0-2 2-2 M7 10V7a5 5 0 0 1 10 0v3 M12 14v3",
    "close": "M6 6l12 12 M6 18L18 6",
    "tray": "M12 3v11 M7 10l5 5 5-5 M4 16v4h16v-4",
    "check": "M4 12l5 5L20 6",
    "filter": "M3 5h18L14 13v6l-4 2v-8z",
}
# The launcher, window and tray use the same 128-unit artwork.
LOGO = """<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="0 0 128 128">
  <path fill="#5A20BD" d="M40 0 H88 C102 0 109 1.4 115.1 5.5 C118.1 7.5 120.5 9.9 122.5 12.9 C126.6 19 128 26 128 40 V88 C128 102 126.6 109 122.5 115.1 C120.5 118.1 118.1 120.5 115.1 122.5 C109 126.6 102 128 88 128 H40 C26 128 19 126.6 12.9 122.5 C9.9 120.5 7.5 118.1 5.5 115.1 C1.4 109 0 102 0 88 V40 C0 26 1.4 19 5.5 12.9 C7.5 9.9 9.9 7.5 12.9 5.5 C19 1.4 26 0 40 0 Z"/>
  <path fill="#FFA7E8" d="M21 54.5 C23.49 54.5 25.5 56.51 25.5 59 V69 C25.5 71.49 23.49 73.5 21 73.5 C18.51 73.5 16.5 71.49 16.5 69 V59 C16.5 56.51 18.51 54.5 21 54.5 Z M35 45.5 C37.76 45.5 40 47.74 40 50.5 V77.5 C40 80.26 37.76 82.5 35 82.5 C32.24 82.5 30 80.26 30 77.5 V50.5 C30 47.74 32.24 45.5 35 45.5 Z"/>
  <path fill="#FFFFFF" d="M54 26 C59.2 26 63 29.8 63 35.3 V52.6 C63 55.2 64.7 56.2 67.2 54.8 C72.8 51.7 78.6 40.9 83.4 34.8 C87.8 29.2 92.8 26 99.2 26 C105.6 26 109.3 30 109.3 35.5 C109.3 42.3 102.3 50.8 92.5 55.4 C85.6 58.7 77.7 60.2 72.3 62.3 C66.8 64.4 66.3 67.1 71.6 70.4 C77.5 74.1 85.4 76 94.9 78 C104.2 80 110.2 84.2 110.2 91.7 C110.2 98.4 105.1 102 98.4 102 C85.7 102 76.2 90.9 69.1 82.1 C65.4 77.5 63 77.5 63 81.8 V92.7 C63 98.2 59.2 102 54 102 C48.8 102 45 98.2 45 92.7 V35.3 C45 29.8 48.8 26 54 26 Z"/>
</svg>"""
ICON_SIZES = (16, 20, 24, 32, 40, 48, 64, 96, 128, 256)


def render(svg, size):
    image = QPixmap(size, size)
    image.fill(Qt.transparent)
    painter = QPainter(image)
    QSvgRenderer(QByteArray(svg.encode())).render(painter)
    painter.end()
    return image


def application_icon():
    """Supply native tray sizes so Qt need not downsample a large bitmap."""
    result = QIcon()
    for size in ICON_SIZES:
        result.addPixmap(render(LOGO, size))
    return result


def icon(name, color=MUTED):
    fill = color if name == "stop" else "none"
    svg = f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
    <path d="{PATHS[name]}" fill="{fill}" stroke="{color}"
     stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round"/></svg>"""
    image = render(svg, 64)
    image.setDevicePixelRatio(2)
    return QIcon(image)
