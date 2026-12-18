package com.thermal.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.thermal.analysis.PALETTES
import com.thermal.analysis.PaletteDef
import com.thermal.analysis.paletteById
import com.thermal.core.PaletteId

class PaletteViewModel : ViewModel() {
    var selectedPaletteId by mutableStateOf(PaletteId.IR_RAINBOW)
        private set
    val palettes: List<PaletteDef> = PALETTES
    val selectedPalette: PaletteDef
        get() = paletteById(selectedPaletteId)!!
    fun selectPalette(id: PaletteId) {
        selectedPaletteId = id
    }
}
