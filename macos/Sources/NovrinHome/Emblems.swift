import NovrinUI

extension Emblem {
    /// A glass house with a heartbeat: how the home is doing.
    static let home = Emblem(light: 0xB8FFF2, middle: 0x1F9C90, dark: 0x0A4650,
                             body: "M102 31a28 28 0 0 1 36 0l66 55a34 34 0 0 1 12 26v66a36 36 0 0 1-36 36H60a36 36 0 0 1-36-36v-66a34 34 0 0 1 12-26Z",
                             marks: [.init("M58 138h26l17-36 25 66 19-30h37", stroke: 13)])
    static let disks = Emblem(light: 0xB9E4FF, middle: 0x2A7FDC, dark: 0x12306E, body: Emblem.square, marks: [
        .init("M70 66h100a14 14 0 0 1 14 14v22a14 14 0 0 1-14 14H70a14 14 0 0 1-14-14V80a14 14 0 0 1 14-14ZM160 82a9 9 0 1 0 .1 0Z"),
        .init("M70 126h100a14 14 0 0 1 14 14v22a14 14 0 0 1-14 14H70a14 14 0 0 1-14-14v-22a14 14 0 0 1 14-14ZM160 142a9 9 0 1 0 .1 0Z", opacity: 0.8),
    ])
    static let temperatures = Emblem(light: 0xFFE0A6, middle: 0xD9742A, dark: 0x6B260C, body: Emblem.drop, marks: [
        .init("M120 82v58", stroke: 15),
        .init("M120 132a22 22 0 1 0 .1 0Z"),
        .init("M150 92h12M150 114h12", stroke: 9, opacity: 0.75),
    ])
    static let services = Emblem(light: 0xD3C4FF, middle: 0x6A45E0, dark: 0x25117A, body: Emblem.diamond, marks: [
        .init("M88 78h18a9 9 0 0 1 9 9v18a9 9 0 0 1-9 9H88a9 9 0 0 1-9-9V87a9 9 0 0 1 9-9ZM134 126h18a9 9 0 0 1 9 9v18a9 9 0 0 1-9 9h-18a9 9 0 0 1-9-9v-18a9 9 0 0 1 9-9Z"),
        .init("M134 78h18a9 9 0 0 1 9 9v18a9 9 0 0 1-9 9h-18a9 9 0 0 1-9-9V87a9 9 0 0 1 9-9ZM88 126h18a9 9 0 0 1 9 9v18a9 9 0 0 1-9 9H88a9 9 0 0 1-9-9v-18a9 9 0 0 1 9-9Z", opacity: 0.7),
    ])
    static let vpn = Emblem(light: 0xCBFFB4, middle: 0x3F9A4A, dark: 0x0F4426, body: Emblem.circle, marks: [
        .init("M120 64l48 17v36c0 32-20 52-48 64-28-12-48-32-48-64V81Z", stroke: 11),
        .init("M99 120l15 15 28-30", stroke: 11, opacity: 0.85),
    ])
    static let backups = Emblem(light: 0xC2D0FF, middle: 0x4460DC, dark: 0x18246F, body: Emblem.folded, marks: [
        .init("M116 84v60M92 122l24 24 24-24", stroke: 13),
        .init("M76 172h80", stroke: 13, opacity: 0.75),
    ])
    static let alerts = Emblem(light: 0xFFC4DE, middle: 0xC23274, dark: 0x5E0F3B, body: Emblem.dome, marks: [
        .init("M120 66c-25 0-41 18-41 43v22l-12 18h106l-12-18v-22c0-25-16-43-41-43Z"),
        .init("M103 158a17 13 0 0 0 34 0Z", opacity: 0.8),
    ])
}
