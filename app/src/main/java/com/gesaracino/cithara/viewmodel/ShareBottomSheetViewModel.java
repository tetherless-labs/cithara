package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;

import com.gesaracino.cithara.library.shares.ShareRevocationBridge;

import java.util.function.Consumer;
import com.gesaracino.cithara.subsonic.models.Share;

public class ShareBottomSheetViewModel extends AndroidViewModel {
    private Share share;

    public ShareBottomSheetViewModel(@NonNull Application application) {
        super(application);

    }

    public Share getShare() {
        return share;
    }

    public void setShare(Share share) {
        this.share = share;
    }

    public void updateShare(String description, Long expires, Consumer<Boolean> onSuccess) {
        ShareRevocationBridge.update(share.getId(), description, expires, onSuccess);
    }

    public void deleteShare(Consumer<Boolean> onSuccess) {
        ShareRevocationBridge.enqueue(share.getId(), onSuccess);
    }
}
