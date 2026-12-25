/// Key names of TV files (spec/keys.json) with their Android key codes. A test compares both lists.
enum Keys {
    static let android: [String: Int] = [
        "power": 26, "home": 3, "back": 4, "menu": 82, "settings": 176, "info": 165, "exit": 4,
        "up": 19, "down": 20, "left": 21, "right": 22, "ok": 23,
        "volume_up": 24, "volume_down": 25, "mute": 164, "channel_up": 166, "channel_down": 167, "input": 178,
        "play_pause": 85, "stop": 86, "rewind": 89, "forward": 90, "previous": 88, "next": 87, "captions": 175,
        "red": 183, "green": 184, "yellow": 185, "blue": 186,
        "0": 7, "1": 8, "2": 9, "3": 10, "4": 11, "5": 12, "6": 13, "7": 14, "8": 15, "9": 16,
    ]
}
