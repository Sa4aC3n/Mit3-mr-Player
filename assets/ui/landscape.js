// Mit3'mr Player Pharaonic Landscapes:
// Original vector artwork featuring the Three Great Pyramids of Giza (with sunlit
// golden facets & glowing pyramidion capstones), the Winged Sun Disk of Ra,
// Temple Obelisks, the Royal Solar Barque on the Nile River, and starry sky.
(function () {
  const P = {
    "pharaoh-gold": { sky: ["#060503", "#1e1408", "#9e6b20"], sun: "#f5c84c", aur: ["#d97706", "#2dd4bf"], m: ["#c8963e", "#5c4018", "#3a280e"], lake: ["#1f170c", "#060503"], shore: "#050402", cap: "#ffe58f", star: "#fde68a" },
    "lapis-nile":   { sky: ["#040917", "#0f2347", "#1e4b6b"], sun: "#f5c857", aur: ["#1d4ed8", "#22d3ee"], m: ["#d4a74a", "#1e3a6e", "#0f2042"], lake: ["#0c2540", "#040917"], shore: "#030610", cap: "#fde047", star: "#bae6fd" },
    "papyrus-sun":  { sky: ["#fef3c7", "#fcd34d", "#d97706"], sun: "#fffbeb", aur: ["#f59e0b", "#0d9488"], m: ["#d99b42", "#9a5b1a", "#6b3d0e"], lake: ["#14b8a6", "#0f766e"], shore: "#452309", cap: "#ffffff", star: "#fef3c7" },
    "black-gold":   { sky: ["#0b0a08", "#2b1d0c", "#b98a3e"], sun: "#f5d78e", aur: ["#be872d", "#f5d78e"], m: ["#8c6b32", "#3a2e22", "#1c150e"], lake: ["#2a2116", "#070707"], shore: "#050505", cap: "#fff3c4", star: "#f5d78e" },
    "aurora-night": { sky: ["#060b18", "#14204a", "#3b2f7a"], sun: "#a5b4fc", aur: ["#6d4aff", "#06b6d4"], m: ["#3b4c85", "#1e2a52", "#0f1734"], lake: ["#1b2550", "#060b18"], shore: "#04070f", cap: "#e0e7ff", star: "#c7d2fe" },
    "honey":        { sky: ["#fff1c7", "#fbd66b", "#f6b93b"], sun: "#fffaf0", aur: ["#f6b93b", "#ffe9a8"], m: ["#d79a4a", "#b8732f", "#8a5223"], lake: ["#5fc6c2", "#2e8f95"], shore: "#5a3518", cap: "#fff9e6", star: "#fff6dc" },
    "burgundy":     { sky: ["#2a0f1d", "#6f173b", "#d48ba4"], sun: "#ffd1dc", aur: ["#a32d56", "#d48ba4"], m: ["#8a3862", "#4d1a38", "#290c1e"], lake: ["#4a1a33", "#1c0812"], shore: "#12050b", cap: "#ffe4ec", star: "#f6c6d4" },
    "aurora-glass": { sky: ["#f5f3ff", "#dbeafe", "#c7d2fe"], sun: "#ffffff", aur: ["#a78bfa", "#67e8f9"], m: ["#b8b5e8", "#9a97d6", "#7c7bc0"], lake: ["#a5f3fc", "#7aa7f5"], shore: "#4c4a8a", cap: "#ffffff", star: "#ffffff" },
    "retro-white":  { sky: ["#fbfaf6", "#ece7dc", "#d9d2c3"], sun: "#ffffff", aur: ["#c8102e", "#111111"], m: ["#a9a397", "#7d776c", "#4a463f"], lake: ["#d9d4c8", "#9b958a"], shore: "#2a2824", cap: "#ffffff", star: "#ffffff" },
    "oled-black":   { sky: ["#000000", "#05080a", "#0d2a30"], sun: "#67d4e8", aur: ["#0e3a44", "#67d4e8"], m: ["#1b3a42", "#0d1c20", "#050c0e"], lake: ["#081215", "#000000"], shore: "#000000", cap: "#67d4e8", star: "#67d4e8" },
  };
  P["midnight-glass"] = P["lapis-nile"];
  P["aurora"] = { ...P["aurora-night"], sky: ["#0c0a18", "#251c45", "#4a3a7a"], aur: ["#c4b5fd", "#67e8f9"] };
  P["frost"] = { ...P["aurora-glass"], aur: ["#93c5fd", "#5eead4"] };

  window.landscapeSVG = function (id) {
    const c = P[id] || P["pharaoh-gold"];
    if (id === "high-contrast") return "";
    const H = 640; // Nile horizon line

    // Deterministic stars in the upper Egyptian sky
    let stars = "";
    let s = 42;
    const rnd = () => ((s = (s * 9301 + 49297) % 233280) / 233280);
    for (let i = 0; i < 36; i++) {
      const sx = (rnd() * 1560 + 20).toFixed(0);
      const sy = (rnd() * 340 + 20).toFixed(0);
      const sr = (rnd() * 1.8 + 0.7).toFixed(1);
      const op = (rnd() * 0.55 + 0.2).toFixed(2);
      stars += `<circle cx="${sx}" cy="${sy}" r="${sr}" fill="${c.star}" opacity="${op}"/>`;
    }

    // Helper to draw a two-faceted Pyramid + Golden Pyramidion Capstone
    function pyramid(cx, peakY, baseLeft, baseRight, ridgeX) {
      const capRatio = 0.14;
      const capY = peakY + (H - peakY) * capRatio;
      const capL = cx + (baseLeft - cx) * capRatio;
      const capM = cx + (ridgeX - cx) * capRatio;
      const capR = cx + (baseRight - cx) * capRatio;
      return `
        <polygon points="${cx},${peakY} ${baseLeft},${H} ${ridgeX},${H}" fill="${c.m[0]}"/>
        <polygon points="${cx},${peakY} ${ridgeX},${H} ${baseRight},${H}" fill="${c.m[1]}"/>
        <polygon points="${cx},${peakY} ${capL.toFixed(1)},${capY.toFixed(1)} ${capM.toFixed(1)},${capY.toFixed(1)}" fill="${c.cap}" opacity=".92"/>
        <polygon points="${cx},${peakY} ${capM.toFixed(1)},${capY.toFixed(1)} ${capR.toFixed(1)},${capY.toFixed(1)}" fill="${c.sun}" opacity=".65"/>
        <line x1="${cx}" y1="${peakY}" x2="${ridgeX}" y2="${H}" stroke="${c.cap}" stroke-opacity=".45" stroke-width="1.5"/>
      `;
    }

    const pyramidsGroup =
      // Distant desert dunes
      `<path d="M0,${H} Q240,575 520,610 T1120,585 T1600,615 L1600,${H} Z" fill="${c.m[2]}" opacity=".75"/>` +
      // Menkaure (Smallest pyramid - left)
      pyramid(350, 470, 190, 520, 390) +
      // Khufu (Great Pyramid - right-center)
      pyramid(1060, 345, 760, 1380, 1135) +
      // Khafre (Center prominent pyramid)
      pyramid(690, 315, 390, 1010, 755) +
      // Temple Obelisks on the left & right banks
      `<polygon points="118,495 123,482 128,495 131,${H} 115,${H}" fill="${c.m[2]}"/>` +
      `<polygon points="118,495 123,482 128,495" fill="${c.cap}" opacity=".85"/>` +
      `<polygon points="1455,475 1461,460 1467,475 1471,${H} 1451,${H}" fill="${c.m[2]}"/>` +
      `<polygon points="1455,475 1461,460 1467,475" fill="${c.cap}" opacity=".85"/>`;

    return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1600 900" preserveAspectRatio="xMidYMid slice" aria-hidden="true">
  <defs>
    <linearGradient id="sky" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="${c.sky[0]}"/><stop offset=".55" stop-color="${c.sky[1]}"/><stop offset="1" stop-color="${c.sky[2]}"/></linearGradient>
    <radialGradient id="sun" cx="800" cy="390" r="480" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="${c.sun}" stop-opacity=".92"/><stop offset=".18" stop-color="${c.sun}" stop-opacity=".42"/><stop offset="1" stop-color="${c.sun}" stop-opacity="0"/></radialGradient>
    <linearGradient id="aur" x1="0" y1="0" x2="1" y2="0"><stop offset="0" stop-color="${c.aur[0]}" stop-opacity="0"/><stop offset=".35" stop-color="${c.aur[0]}"/><stop offset=".7" stop-color="${c.aur[1]}"/><stop offset="1" stop-color="${c.aur[1]}" stop-opacity="0"/></linearGradient>
    <linearGradient id="lake" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="${c.lake[0]}"/><stop offset="1" stop-color="${c.lake[1]}"/></linearGradient>
    <linearGradient id="streak" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="${c.sun}" stop-opacity=".75"/><stop offset="1" stop-color="${c.sun}" stop-opacity="0"/></linearGradient>
    <filter id="soft" x="-20%" y="-50%" width="140%" height="200%"><feGaussianBlur stdDeviation="26"/></filter>
    <filter id="ripple" x="0" y="0" width="100%" height="100%"><feGaussianBlur stdDeviation="3.5 1.5"/></filter>
  </defs>
  <rect width="1600" height="900" fill="url(#sky)"/>
  <g>${stars}</g>
  <g filter="url(#soft)" opacity=".52">
    <path d="M-50,240 C280,120 540,300 820,190 S1300,110 1650,230 L1650,310 C1300,200 1080,280 820,280 S300,230 -50,330 Z" fill="url(#aur)"/>
  </g>
  <rect width="1600" height="900" fill="url(#sun)"/>

  <!-- Sacred Sun Disk of Ra & Subtle Winged Solar Rays above Khafre & Khufu -->
  <g opacity=".85">
    <circle cx="875" cy="365" r="44" fill="${c.sun}"/>
    <circle cx="875" cy="365" r="64" fill="none" stroke="${c.cap}" stroke-opacity=".3" stroke-width="1.5" stroke-dasharray="6 4"/>
    <path d="M810,365 C730,345 640,350 560,375 C640,368 725,372 810,376 Z" fill="${c.cap}" opacity=".32"/>
    <path d="M940,365 C1020,345 1110,350 1190,375 C1110,368 1025,372 940,376 Z" fill="${c.cap}" opacity=".32"/>
  </g>

  <!-- Giza Pyramids & Obelisks -->
  <g>${pyramidsGroup}</g>

  <!-- Nile River & Shimmering Reflections -->
  <rect y="${H}" width="1600" height="${900 - H}" fill="url(#lake)"/>
  <line x1="0" y1="${H}" x2="1600" y2="${H}" stroke="${c.cap}" stroke-opacity=".35" stroke-width="1.5"/>
  <g transform="translate(0 ${2 * H}) scale(1 -1)" opacity=".34" filter="url(#ripple)">
    ${pyramidsGroup}
  </g>
  <rect x="852" y="${H}" width="46" height="210" rx="23" fill="url(#streak)" opacity=".48" filter="url(#ripple)"/>

  <!-- Royal Solar Barque (مركب الشمس الفرعوني) on the Nile -->
  <g transform="translate(1160, 695)" opacity=".85">
    <path d="M0,18 Q55,36 115,18 Q130,8 138,-8 Q126,6 110,12 L15,12 Q3,5 -8,-10 Q-2,7 0,18 Z" fill="${c.shore}"/>
    <path d="M52,12 L52,-38 L92,4 Z" fill="${c.sun}" opacity=".75"/>
    <path d="M49,12 L49,-34 L22,6 Z" fill="${c.cap}" opacity=".55"/>
  </g>

  <!-- Golden Nile Ripples -->
  <g stroke="${c.sun}" stroke-opacity=".26" stroke-width="2" stroke-linecap="round">
    <path d="M740 ${H + 35}h110M910 ${H + 58}h130M790 ${H + 92}h85M940 ${H + 125}h70M660 ${H + 145}h95M420 ${H + 75}h80"/>
  </g>
  <path d="M0,900 L0,828 C180,798 340,840 530,818 C710,796 860,848 1030,850 C1190,852 1310,880 1440,900 Z" fill="${c.shore}" opacity=".92"/>
</svg>`;
  };
})();
