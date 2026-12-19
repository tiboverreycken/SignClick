package com.klanting.signclick.storageLayer;

import com.tverreycken.statefulsql.ClassFlush;

@ClassFlush
public class SaveFile {
    /*
    * SQL variant of 1 json file
    * */

    private String content;

    public SaveFile(String content){
        this.content = content;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }
}
