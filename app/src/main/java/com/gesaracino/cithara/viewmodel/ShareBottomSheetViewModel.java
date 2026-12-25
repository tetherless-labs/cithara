package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;

import com.gesaracino.cithara.library.shares.ShareRevocationBridge;
import com.gesaracino.cithara.library.shares.ShareValue;

import java.util.function.Consumer;
import com.gesaracino.cithara.subsonic.models.Share;

public class ShareBottomSheetViewModel extends AndroidViewModel {
    private Share share;
    private ShareValue listedValue;

    public ShareBottomSheetViewModel(@NonNull Application application) {
        super(application);

    }

    public Share getShare() {
        return share;
    }

    /** @param listedValue the server's value of the share: {@code share} may show a waiting edit instead */
    public void setShare(Share share, @Nullable ShareValue listedValue) {
        this.share = share;
        this.listedValue = listedValue;
    }

    public void updateShare(String description, Long expires, Consumer<Boolean> onSuccess) {
        ShareRevocationBridge.update(share.getId(), description, expires, listedValue, onSuccess);
    }

    public void deleteShare(Consumer<Boolean> onSuccess) {
        ShareRevocationBridge.enqueue(share.getId(), onSuccess);
    }
}
