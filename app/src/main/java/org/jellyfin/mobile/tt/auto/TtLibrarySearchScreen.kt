package org.jellyfin.mobile.tt.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template

/** Tuner-Tags: Suche in der Mediathek mit der Tastatur von Android Auto (nur im Stand, vom Auto vorgegeben). */
class TtLibrarySearchScreen(carContext: CarContext, private val onSearch: (String) -> Unit) : Screen(carContext) {
    override fun onGetTemplate(): Template =
        SearchTemplate.Builder(
            object : SearchTemplate.SearchCallback {
                override fun onSearchSubmitted(searchText: String) {
                    onSearch(searchText)
                    screenManager.pop()
                }
            },
        )
            .setHeaderAction(Action.BACK)
            .setSearchHint("Filme, Serien, Musik suchen")
            .setShowKeyboardByDefault(true)
            .setItemList(ItemList.Builder().build())
            .build()
}
