package com.meridian.watch.ble

import java.util.Locale

/** Names of the watch's workout types, from the vendor SDK's WorkoutType. */
object WorkoutTypes {
    /** Plain "Workout", which the watch also reports when it does not say what was done. */
    const val DEFAULT = 0
    const val OUTDOOR_WALKING = 1
    const val OUTDOOR_RUNNING = 2
    const val OUTDOOR_CYCLING = 5

    fun name(type: Int): String = NAMES[type] ?: "Workout (type %d)".format(Locale.ROOT, type)

    /** Every known type with its name. Some names occur twice, because the SDK lists some sports twice. */
    val NAMES: Map<Int, String> = mapOf(
        0 to "Workout", 1 to "Outdoor walking", 2 to "Outdoor running", 3 to "Setting-up exercise", 4 to "Swimming",
        5 to "Outdoor cycling", 7 to "Mountaineering", 10 to "Indoor cycling", 11 to "Weight training",
        13 to "Indoor walking", 14 to "Indoor running", 15 to "Yoga", 16 to "Strength training",
        17 to "Elliptical training", 18 to "Stepper", 19 to "Dance", 20 to "Badminton", 21 to "Basketball",
        22 to "Free exercise", 23 to "Hiking", 24 to "Cross country", 25 to "Rowing machine", 26 to "Climbing",
        27 to "Football", 28 to "Ping pong", 29 to "Rugby", 30 to "Tennis", 31 to "Volleyball", 32 to "Wrestling",
        33 to "Boxing", 34 to "Pilates", 35 to "Hip hop", 36 to "Golf", 37 to "Surfing", 38 to "Canoeing",
        39 to "Ice skating", 40 to "Treadmill", 41 to "Hunting", 42 to "Fishing", 43 to "Skateboarding",
        44 to "Karate", 45 to "Rope skipping", 46 to "Cricket", 47 to "Stretching", 48 to "Judo",
        49 to "Martial arts", 50 to "Gymnastic", 51 to "Sit-ups", 52 to "Race walking", 53 to "Marathon",
        54 to "Unicycle", 55 to "BMX", 56 to "Rollerskating", 57 to "Ab roller", 58 to "Walking machine",
        59 to "Hula hoop", 60 to "Darts", 61 to "Baseball", 62 to "Billiard", 63 to "Shuttlecock", 64 to "Polo",
        65 to "Squash", 66 to "Bowling", 67 to "Gym ball", 68 to "Hockey", 69 to "Ballet", 70 to "Quick step",
        71 to "Jive", 72 to "Belly dance", 73 to "Tango", 74 to "Shaping", 75 to "Pole dance", 76 to "Cha cha",
        77 to "Rumba", 78 to "Jazz", 79 to "Samba", 80 to "Paso doble", 81 to "Waltz", 82 to "Muay thai",
        83 to "Taekwondo", 84 to "Free fight", 85 to "Sanda", 86 to "Jeet kune do", 87 to "MMA", 88 to "Kickboxing",
        89 to "Tai chi", 90 to "Sambo", 91 to "Mulan quan", 92 to "Sumo", 93 to "Aikido", 94 to "Frisbee",
        95 to "Gliding", 96 to "Tug of war", 97 to "Hot air balloon", 98 to "Parkour", 99 to "Car race",
        100 to "Sailing", 101 to "Motorcycle race", 102 to "Explore", 103 to "Motor boat", 104 to "Drift",
        105 to "Rowing", 106 to "Bungee", 107 to "Parachuting", 108 to "Horse race", 109 to "HIIT",
        110 to "Core training", 111 to "Aerobic training", 112 to "Anaerobic training", 113 to "Mixed training",
        114 to "Flexibility training", 115 to "Meditation", 116 to "Indoor fitness", 117 to "Stepping",
        118 to "Boat racing", 119 to "Dog walking", 120 to "Curling", 121 to "Outdoor ice skating",
        122 to "Indoor ice skating", 123 to "Skiing", 124 to "Biathlon", 125 to "Handball", 126 to "Softball",
        127 to "Croquet", 128 to "Beach volleyball", 129 to "Dodgeball", 130 to "American football",
        131 to "Square dance", 132 to "Ballroom dance", 133 to "Zumba", 134 to "Disco", 135 to "Latin",
        136 to "Tap dance", 137 to "Fencing", 138 to "Horse riding", 139 to "Archery", 140 to "Steeplechase",
        141 to "Kite flying", 142 to "Horizontal bar", 143 to "Parallel bars", 144 to "Stairs climbing",
        145 to "Indoor swimming", 146 to "Outdoor swimming", 147 to "Sepak takraw", 148 to "Kendo", 149 to "Savate",
        150 to "Kabaddi", 151 to "Trampoline", 152 to "ATV", 154 to "Dragon boat racing", 155 to "Parasailing",
        156 to "Plank", 157 to "Kayaking", 158 to "Water sports", 159 to "Water activities", 160 to "Snow mobiling",
        161 to "Sled", 162 to "Cross-country skiing", 163 to "Snowboarding", 164 to "Snowshoeing",
        165 to "Snow sport", 166 to "Extreme sports", 167 to "Triathlons", 168 to "Handcycling",
        169 to "Track and field", 170 to "Steeplechase", 172 to "Resistance training", 173 to "CrossFit",
        174 to "Group calisthenics", 175 to "Yoga cat pose", 176 to "Yoga cow pose", 177 to "Yoga cobra pose",
        178 to "Yoga hero 1", 179 to "Yoga hero 2", 180 to "Yoga hero 3", 181 to "Yoga rolling", 182 to "CrossFit",
        183 to "Functional training", 184 to "Physical training", 185 to "Body combat", 186 to "Circuit training",
        187 to "Aerobics", 188 to "Calisthenics", 189 to "P90X", 190 to "Kettlebell training",
        191 to "Stair climbing machine", 193 to "Barre", 194 to "Mind body", 195 to "Flexibility",
        196 to "Mixed cardio", 197 to "Cross training", 198 to "Step training", 199 to "General exercise",
        200 to "Diving", 201 to "Water fitness", 202 to "Freestyle swimming", 203 to "Breaststroke swimming",
        204 to "Backstroke swimming", 205 to "Butterfly swimming", 206 to "Ice sports", 208 to "Beach soccer",
        209 to "Beach volleyball", 211 to "Racquetball", 212 to "Gateball", 213 to "Pickleball", 214 to "Lacrosse",
        215 to "Water polo", 216 to "Ice hockey", 217 to "Ball games", 218 to "General dance", 219 to "Battle game",
        220 to "Swing", 221 to "Stair climbing", 222 to "Scooter riding", 224 to "Team sports",
        225 to "Fitness gaming", 226 to "Equestrian sports", 227 to "Play", 228 to "Whitewater rafting",
        229 to "Stand-up paddling", 230 to "Scuba diving", 231 to "Kitesurfing", 232 to "Wakeboarding",
        233 to "Windsurfing", 234 to "Orienteering", 235 to "Recreational sports", 236 to "Elevator",
        237 to "Escalator", 238 to "Gardening", 239 to "House work", 240 to "In vehicle", 241 to "Still",
        242 to "Tilting", 243 to "Wheelchair", 244 to "Plate tennis", 256 to "Freestyle",
        257 to "Integrated training", 258 to "Cross country run", 259 to "Aerobic training",
        260 to "Swimming in a pool", 261 to "Backstroke swimming", 262 to "Snow sports", 263 to "Sledge",
        264 to "Leisure sports", 265 to "Breaststroke", 266 to "Elliptical machine", 267 to "Triathlon",
        268 to "Jump rope", 269 to "Parachute", 270 to "Athletics", 271 to "Indoor cycle", 272 to "Indoor run",
        273 to "Indoor walk", 274 to "Indoor fitness", 275 to "Racing", 276 to "Flexibility training", 277 to "TRX",
        278 to "Table tennis", 279 to "Rafting", 280 to "Kayak", 281 to "Stair climber", 282 to "Jet skiing",
        283 to "Equestrian", 284 to "Strength training", 285 to "Latin", 286 to "Swimming in open waters",
        287 to "Jazz", 288 to "Ballroom dance", 289 to "Mixed training", 290 to "Paraglider", 291 to "Water skiing",
        292 to "Speed skating", 293 to "Scooter", 294 to "Outdoor cycle", 295 to "Outdoor run",
        296 to "Outdoor ice skating", 297 to "Outdoor walk", 298 to "Square dance", 299 to "Butterfly stroke",
        300 to "Climbing", 301 to "Bungee", 302 to "Ballet", 911 to "GPS walk", 912 to "GPS run",
        913 to "GPS cycling", 914 to "GPS cross country", 915 to "GPS hiking", 916 to "Fin swimming",
    )
}
