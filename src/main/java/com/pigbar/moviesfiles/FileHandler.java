package com.pigbar.moviesfiles;

import com.pigbar.moviesfiles.utils.ContentCleaner;
import com.pigbar.moviesfiles.utils.FileNameUtil;
import com.pigbar.moviesfiles.utils.FtpUtil;
import org.apache.commons.net.ftp.FTPClient;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.logging.Logger;

public class FileHandler {
    public final static String MOVIES_DIR = "/sda2/data/Movies";
    // Stable part of the remote path; the "/sdaX" mount prefix is resolved at runtime.
    public final static String MOVIES_SUBPATH = "data/Movies";
    public final static String USER = "anonymous";
    public final static String PSW = "";
    public final static String HOST_NAME = "192.168.50.1";
    public final static int DEFAULT_PORT = 0;
    public final static String DOWNLOAD_DIR = "/home/pigbar/Torrents/Downloaded";
    /**
     * Recognised movie extensions, upper case and dot-prefixed. Immutable and filled
     * once at class-init: it used to be an empty list appended to from the constructor,
     * so every extra {@code new FileHandler()} duplicated all of the entries.
     */
    public final static List<String> moviesExt =
            List.of(".MP4", ".MKV", ".MOV", ".AVI", ".AVCHD", ".WEBM", ".FLV");
    public final static Logger logger = Logger.getLogger(FileHandler.class.getName());

    public void processDownloadedMovies(boolean overrideExistingFiles) {
        renameFilesInDirectory(DOWNLOAD_DIR);
        moveFilesToRemoteFtp(HOST_NAME, DEFAULT_PORT, USER, PSW, DOWNLOAD_DIR, MOVIES_DIR, overrideExistingFiles);
    }

    public void processFtpFiles(){
        renameFilesInFtp(MOVIES_DIR, HOST_NAME, DEFAULT_PORT, USER, PSW);
    }

    public void moveFilesToRemoteFtp(String hostName, int defaultPort, String user, String psw, String localDir,
                                     String remoteDir, boolean overrideExistingFiles) {
        FTPClient ftpClient = null;
        try {
            ftpClient = FtpUtil.getConnectedClient(hostName, defaultPort, user, psw);
            String resolvedRemoteDir = FtpUtil.resolveRemoteBase(ftpClient, MOVIES_SUBPATH, remoteDir);
            if (!resolvedRemoteDir.equals(remoteDir)) {
                logger.info("Resolved remote dir to : " + resolvedRemoteDir);
            }
            moveFilesToRemoteFtp(ftpClient, localDir, resolvedRemoteDir, overrideExistingFiles);
        } catch (Exception ex) {
            logger.severe("Error: " + ex.getMessage());
            throw new RuntimeException("Error in getConnectedClient", ex);
        } finally {
            if (ftpClient != null && ftpClient.isConnected()) {
                try {
                    ftpClient.quit();
                    ftpClient.disconnect();
                } catch (IOException ex) {
                    logger.severe("Error: " + ex.getMessage());
                }
            }
        }
    }

    public void moveFilesToRemoteFtp(FTPClient ftpClient, String localDir, String remoteDir, boolean overrideExistingFiles) {
        File rootDir = new File(localDir);
        if (rootDir.isDirectory()) {
            logger.info("Moving Dir : " + rootDir.getName());
            String localDirPath = rootDir.getAbsolutePath();
            if (!localDirPath.equalsIgnoreCase(DOWNLOAD_DIR)) {
                if (!FtpUtil.isExistPath(remoteDir, ftpClient)) {
                    try {
                        if (ftpClient.makeDirectory(remoteDir)) {
                            logger.info(" Directory created : " + remoteDir);
                        } else {
                            logger.severe(" Error, cannot create Directory : " + remoteDir);
                            return;
                        }
                    } catch (IOException ex) {
                        logger.severe("Error: " + ex.getMessage());
                        throw new RuntimeException("Error in existPath", ex);
                    }
                } else if (!overrideExistingFiles){
                    logger.info("Directory already exist, doing nothing : " + remoteDir);
                    return;
                }
            }
            File[] filesInDir = rootDir.listFiles();
            assert filesInDir != null;
            for (File fileInDir : filesInDir) {
                boolean canDelete = true;
                if (fileInDir.isDirectory()) {
                    moveFilesToRemoteFtp(ftpClient, fileInDir.getAbsolutePath(),
                            remoteDir + File.separator + fileInDir.getName(), overrideExistingFiles);
                } else {
                    if (FtpUtil.uploadFile(ftpClient, remoteDir, fileInDir)) {
                        logger.info("    File moved to ftp : " + remoteDir + File.separator + fileInDir.getName());
                    } else {
                        logger.severe("    Error moving file to ftp : " + remoteDir + File.separator +
                                fileInDir.getName());
                        canDelete = false;
                    }
                }
                if (!canDelete) {
                    logger.info("Keeping local file (upload failed) : " + fileInDir.getName());
                } else if (fileInDir.delete()){
                    logger.info("File/directory deleted : " + fileInDir.getName());
                } else {
                    logger.info("Cannot delete file//directory : " + fileInDir.getName());
                }
            }

        } else {
            throw new RuntimeException("Not valid root dir for moving files");
        }
    }

    public void renameFilesInDirectory(String directory) {
        File rootDir = new File(directory);
        if (!rootDir.isDirectory()) {
            throw new RuntimeException("Not valid root dir");
        }
        logger.info("Processing Dir : " + rootDir.getName());
        File[] filesInDir = rootDir.listFiles();
        if (filesInDir == null) {
            return;
        }
        String movieBaseName = null; // formatted basename of the first movie file found
        for (File fileInDir : filesInDir) {
            if (fileInDir.isDirectory()) {
                renameFilesInDirectory(fileInDir.getAbsolutePath());
                continue;
            }
            String originalName = fileInDir.getName();
            String frmtFileName = FileNameUtil.formatFileName(originalName);
            String fileExt = FileNameUtil.getExtFromFileName(originalName).toUpperCase();
            if (movieBaseName == null && moviesExt.contains(fileExt)) {
                movieBaseName = FileNameUtil.getFileNameWithOutExt(frmtFileName);
            }
            // Rename every file (not only movies) so no special character reaches the FTP.
            if (!originalName.equals(frmtFileName)) {
                logger.info("Processing file : " + originalName);
                File newFile = new File(fileInDir.getParent() + File.separator + frmtFileName);
                if (fileInDir.renameTo(newFile)) {
                    logger.info("file renamed to : " + newFile.getAbsolutePath());
                } else {
                    logger.info("Cannot rename file : " + newFile.getAbsolutePath());
                }
            }
        }
        // Rename the directory itself: to the movie basename when a movie is present
        // (Plex convention), otherwise to a sanitised version of its own name so that
        // no non-ASCII folder name reaches the FTP. The top download dir is never renamed.
        if (rootDir.getAbsolutePath().equalsIgnoreCase(DOWNLOAD_DIR)) {
            return;
        }
        // An extras folder keeps the name it has: Plex finds local extras by folder name,
        // so renaming one after the movie beside it would hide its contents. The files
        // inside it have still been sanitised by the loop above.
        if (FileNameUtil.isExtrasDirName(rootDir.getName())) {
            logger.info("Extras folder, keeping its name : " + rootDir.getName());
            return;
        }
        String newDirName = (movieBaseName != null && !movieBaseName.isEmpty())
                ? movieBaseName
                : ContentCleaner.cleanContent(rootDir.getName());
        if (newDirName == null || newDirName.isEmpty()) {
            return;
        }
        String newDirPath = rootDir.getParent() + File.separator + newDirName;
        if (!newDirPath.equals(rootDir.getAbsolutePath())) {
            File newDir = new File(newDirPath);
            if (rootDir.renameTo(newDir)) {
                logger.info("Dir renamed to : " + newDir.getAbsolutePath());
            } else {
                logger.info("Cannot rename dir to : " + newDir.getAbsolutePath());
            }
        }
    }

    public void renameFilesInFtp(String rootPath, String hostName, int defaultPort, String user, String psw){
        FTPClient ftpClient = null;
        try {
            ftpClient = FtpUtil.getConnectedClient(hostName, defaultPort, user, psw);
            String resolvedRoot = FtpUtil.resolveRemoteBase(ftpClient, MOVIES_SUBPATH, rootPath);
            if (!resolvedRoot.equals(rootPath)) {
                logger.info("Resolved remote dir to : " + resolvedRoot);
            }
            FtpUtil.checkAndRenameFtpFilesInRootDir(resolvedRoot, moviesExt, ftpClient);
        } catch (Exception ex) {
            logger.severe("Error: " + ex.getMessage());
            throw new RuntimeException("Error in renameFilesInFtp", ex);
        } finally {
            if (ftpClient != null && ftpClient.isConnected()) {
                try {
                    ftpClient.quit();
                    ftpClient.disconnect();
                } catch (IOException ex) {
                    logger.severe("Error: " + ex.getMessage());
                }
            }
        }
    }
}
