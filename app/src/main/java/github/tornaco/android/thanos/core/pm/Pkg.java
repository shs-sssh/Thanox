package github.tornaco.android.thanos.core.pm;

import android.os.Binder;
import android.os.Parcel;
import android.os.Parcelable;

import java.util.Objects;

import github.tornaco.android.thanos.core.annotation.Keep;

/**
 * Thanox package/user key model. User IDs are derived from the Linux Android
 * UID layout so this class can compile against the public SDK without hidden
 * UserHandle APIs.
 */
@Keep
public class Pkg implements Parcelable {
    private static final int PER_USER_RANGE = 100000;
    private static final int USER_SYSTEM = 0;

    private final String pkgName;
    private final int userId;

    public Pkg(String pkgName, int userId) {
        this.pkgName = pkgName;
        this.userId = userId;
    }

    protected Pkg(Parcel in) {
        pkgName = in.readString();
        userId = in.readInt();
    }

    public static final Creator<Pkg> CREATOR = new Creator<Pkg>() {
        @Override
        public Pkg createFromParcel(Parcel in) {
            return new Pkg(in);
        }

        @Override
        public Pkg[] newArray(int size) {
            return new Pkg[size];
        }
    };

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel parcel, int flags) {
        parcel.writeString(pkgName);
        parcel.writeInt(userId);
    }

    public String getPkgName() {
        return pkgName;
    }

    public int getUserId() {
        return userId;
    }

    @Override
    public String toString() {
        return "Pkg{" + "pkgName='" + pkgName + '\'' + ", userId=" + userId + '}';
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (other == null || getClass() != other.getClass()) return false;
        Pkg pkg = (Pkg) other;
        return userId == pkg.userId && Objects.equals(pkgName, pkg.pkgName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(pkgName, userId);
    }

    public static Pkg newPkg(String pkgName, int userId) {
        return new Pkg(pkgName, userId);
    }

    public static Pkg from(String pkgName, int uid) {
        return new Pkg(pkgName, Math.max(0, uid) / PER_USER_RANGE);
    }

    public static Pkg systemUserPkg(String pkgName) {
        return new Pkg(pkgName, USER_SYSTEM);
    }

    public static Pkg currentUserPkg(String pkgName) {
        return new Pkg(pkgName, Math.max(0, Binder.getCallingUid()) / PER_USER_RANGE);
    }
}
