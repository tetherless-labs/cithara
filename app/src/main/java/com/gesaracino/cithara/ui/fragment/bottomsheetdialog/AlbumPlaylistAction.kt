package com.gesaracino.cithara.ui.fragment.bottomsheetdialog

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.subsonic.models.Child
import java.util.function.Consumer

/** Wait for the sheet's existing track request, handling its answer only once. */
internal object AlbumPlaylistAction {
    @JvmStatic
    fun run(tracks: LiveData<List<Child>>, owner: LifecycleOwner, onResult: Consumer<List<Child>>) {
        val observer = object : Observer<List<Child>> {
            override fun onChanged(songs: List<Child>) {
                tracks.removeObserver(this)
                onResult.accept(songs)
            }
        }
        tracks.observe(owner, observer)
    }
}
