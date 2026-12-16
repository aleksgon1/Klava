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
LOGO = """<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256" viewBox="0 0 64 64">
<rect x="1" y="1" width="62" height="62" rx="18" fill="#61ebc6"/>
<path d="M12 30v7 M22 21v22 M32 13v38 M42 19v23 M52 27v8"
 stroke="#10231f" stroke-width="5.5" stroke-linecap="round"/></svg>"""


def render(svg, size):
    image = QPixmap(size, size)
    image.fill(Qt.transparent)
    painter = QPainter(image)
    QSvgRenderer(QByteArray(svg.encode())).render(painter)
    painter.end()
    return image


def icon(name, color=MUTED):
    fill = color if name == "stop" else "none"
    svg = f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
    <path d="{PATHS[name]}" fill="{fill}" stroke="{color}"
     stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round"/></svg>"""
    image = render(svg, 64)
    image.setDevicePixelRatio(2)
    return QIcon(image)
