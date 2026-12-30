package com.sdvsync.fileaccess;

import android.os.ParcelFileDescriptor;

interface IFileService {
    void destroy() = 16777114;
    boolean fileExists(String path) = 1;
    String[] listDirectory(String path) = 2;
    byte[] readFileChunk(String path, long offset, int length) = 3;
    long getFileSize(String path) = 4;
    void writeFileChunk(String path, in byte[] data, long offset) = 5;
    void deleteFile(String path) = 6;
    void createDirectory(String path) = 7;
    boolean renameFile(String fromPath, String toPath) = 8;
    // Fixed-target, read-only game process status; never accepts shell input.
    int queryGameProcessStatus() = 9;
    // Fixed Cinderbox Mods/GameFiles roots; read-only, bounded observations.
    String[] listLocalReadFolder(String destination, String relative) = 10;
    byte[] readLocalModManifest(String destination, String relative) = 11;
    byte[] transactModFolders(in byte[] request) = 12;
    void transactModArchive(in ParcelFileDescriptor request, in ParcelFileDescriptor response) = 13;
    void transactModFoldersStream(in ParcelFileDescriptor request, in ParcelFileDescriptor response) = 14;
    void transactGameDeployment(in ParcelFileDescriptor request, in ParcelFileDescriptor response) = 15;
    byte[] readSmapiConsoleWindow() = 16;
    ParcelFileDescriptor openSmapiLogUpload() = 17;
    byte[] readSmapiConsoleWindowFor(boolean crash) = 18;
    ParcelFileDescriptor openSmapiLogUploadFor(boolean crash) = 19;
}
